package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.TimelinesClient
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusPage
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.data.store.AccountEntity
import dev.mycroblog.core.data.store.PostEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineLoader
import io.ktor.client.engine.HttpClientEngine
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The one component that writes the timelines of a reader context into the store (ADR-0008 §1). Screens read what it
 * wrote through [TimelineRepository].
 */
@Singleton
class TimelineSync @Inject constructor(
    private val engine: HttpClientEngine,
    private val database: StoreDatabase,
    private val readers: ReaderRepository,
    private val accounts: AccountRepository? = null,
) : TimelineLoader {
    private val dao = database.timelines()
    private val writing = Mutex()
    private val records = DecodedCache(PostRecord.serializer())
    private val authors = DecodedCache(Account.serializer())
    internal val accountStreams = accounts?.accountStreams ?: AccountStreams { contextClient(engine, null, it) }

    /**
     * Reads the newest page and follows its cursor until it meets the stored order, up to [MAX_PAGES] pages; the new
     * posts go on top of the stored ones. If it does not meet them, the stored order is replaced (ADR-0008 §3). With
     * nothing stored, it reads the newest page only.
     */
    override suspend fun refresh(context: ReaderContext, timeline: Timeline): TimelineLoad = writing.withLock {
        guarded { refreshLocked(context, timeline) }
    }

    private suspend fun refreshLocked(context: ReaderContext, timeline: Timeline): TimelineLoad {
        val stored = dao.ids(context.key, timeline.apiName)
        // With nothing stored there is nothing to meet: the newest page is the timeline, and older ones load as the
        // reader scrolls, so that opening a timeline costs one request of the server's rate limit.
        if (stored.isEmpty()) return loadNewestPage(context, timeline)
        val positions = stored.withIndex().associate { it.value to it.index }
        val statuses = mutableListOf<Status>()
        var cursor: String? = null
        var tail = emptyList<String>()
        var trimmed = false
        var covered = emptyList<String>()
        for (number in 1..MAX_PAGES) {
            val page = when (val result = fetch(context, timeline, cursor)) {
                is Fetched.Page -> result.page
                is Fetched.Failure -> return fail(context, timeline, result.failure)
            }
            // Keep the whole overlap: edits and deletions may have happened while disconnected.
            statuses += page.items
            cursor = page.nextCursor
            if (cursor == null) covered = stored
            if (cursor == null) break
            val last = page.items.mapNotNull { positions[it.id.toString()] }.maxOrNull() ?: continue
            covered = stored.take(last + 1)
            tail = stored.drop(last + 1)
            if (tail.isNotEmpty()) {
                val state = dao.timeline(context.key, timeline.apiName)
                cursor = state?.nextCursor
                trimmed = state?.trimmed == true
            }
            break
        }
        val answered = statuses.map { it.id.toString() }.distinct()
        val ids = (keeping(hidden(context, timeline), covered, answered) + tail).distinct()
        write(context, timeline, statuses, ids, cursor, trimmed)
        return TimelineLoad.Loaded
    }

    /** The entries of [timeline] that a block or a mute hides now. */
    private suspend fun hidden(context: ReaderContext, timeline: Timeline): Set<String> {
        val exclusions = dao.exclusions(context).first()
        if (exclusions.isEmpty) return emptySet()
        return withContext(Dispatchers.Default) {
            dao.rows(context.key, timeline.apiName).first().mapNotNull { it.toPost(records, authors) }
                .filter { exclusions.hides(it, timeline.place) }.mapTo(mutableSetOf()) { it.id }
        }
    }

    private suspend fun loadNewestPage(context: ReaderContext, timeline: Timeline): TimelineLoad {
        val page = when (val result = fetch(context, timeline, cursor = null)) {
            is Fetched.Page -> result.page
            is Fetched.Failure -> return fail(context, timeline, result.failure)
        }
        write(context, timeline, page.items, page.items.map { it.id.toString() }.distinct(), page.nextCursor)
        return TimelineLoad.Loaded
    }

    override suspend fun reload(context: ReaderContext, timeline: Timeline): TimelineLoad = writing.withLock {
        guarded { loadNewestPage(context, timeline) }
    }

    /** Appends the next older page to the stored order; at the end of the timeline it does nothing. */
    override suspend fun loadOlder(context: ReaderContext, timeline: Timeline): TimelineLoad = writing.withLock {
        guarded { loadOlderLocked(context, timeline) }
    }

    private suspend fun loadOlderLocked(context: ReaderContext, timeline: Timeline): TimelineLoad {
        val state = dao.timeline(context.key, timeline.apiName)
        if (state == null || !state.loaded) return refreshLocked(context, timeline)
        val cursor = state.nextCursor ?: return TimelineLoad.Loaded
        val page = when (val result = fetch(context, timeline, cursor)) {
            is Fetched.Page -> result.page
            is Fetched.Failure -> return fail(context, timeline, result.failure)
        }
        val stored = dao.ids(context.key, timeline.apiName)
        val ids = (stored + page.items.map { it.id.toString() }).distinct()
        write(context, timeline, page.items, ids, page.nextCursor)
        return TimelineLoad.Loaded
    }

    /**
     * Cuts every timeline to its newest [MAX_ENTRIES] posts, keeps the [MAX_THREADS] threads read last, and drops the
     * records none holds, as at launch. A store that fails is left as it is, to be pruned at the next launch.
     */
    suspend fun prune() {
        writing.withLock { guarded { dao.prune(MAX_ENTRIES, MAX_THREADS).let { TimelineLoad.Loaded } } }
    }

    /**
     * The outcome of [block], or [TimelineFailure.Unexpected] when the store throws: a failure of the store never
     * escapes to a screen. Cancellation still propagates.
     */
    private inline fun guarded(block: () -> TimelineLoad): TimelineLoad = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        TimelineLoad.Failed(TimelineFailure.Unexpected)
    }

    private suspend fun fail(context: ReaderContext, timeline: Timeline, failure: TimelineFailure): TimelineLoad {
        if (failure == TimelineFailure.NotOffered && timeline is PublicTimeline) {
            if (context.accountId == null) readers.hide(context, timeline) else accounts?.hide(context, timeline)
        }
        return TimelineLoad.Failed(failure)
    }

    private suspend fun write(
        context: ReaderContext,
        timeline: Timeline,
        statuses: List<Status>,
        ids: List<String>,
        nextCursor: String?,
        trimmed: Boolean = false,
    ) {
        val (posts, accounts) = withContext(Dispatchers.Default) {
            val records = statuses.map { it.toRecords() }
            val posts = records.flatMap { it.posts }.map { it.toEntity(context) }
            val accounts = records.flatMap { it.accounts }.distinctBy { it.id }.map { it.toEntity(context) }
            posts to accounts
        }
        this.accounts.writeForContext(context) {
            dao.write(posts, accounts, context.key, timeline.apiName, ids, nextCursor, trimmed)
        }
    }

    /** The server starts at the instant of subscription. Read the gap while the stream buffers new events. */
    override suspend fun stream(context: ReaderContext, timeline: Timeline, onRefresh: (TimelineLoad) -> Unit) {
        if (context.accountId == null) return
        if (timeline == HomeTimeline) {
            accountStreams.collect(
                context,
                onOpen = {
                    onRefresh(refresh(context, timeline))
                    refreshExclusions(context)
                },
                onEvent = { applyEvent(context, timeline, it) },
            )
            return
        }
        readTimelineStream(
            client = { contextClient(engine, accounts, context) },
            timeline = timeline,
            onOpen = { onRefresh(refresh(context, timeline)) },
            onNotOffered = { onRefresh(fail(context, timeline, TimelineFailure.NotOffered)) },
            onEvent = { applyEvent(context, timeline, it) },
        )
    }

    internal suspend fun refreshExclusions(context: ReaderContext) {
        guarded {
            contextClient(engine, accounts, context).use { it.refreshExclusions(context, dao, accounts) }
            TimelineLoad.Loaded
        }
    }

    /** Edits affect every timeline and thread of this context. Only a new entry changes the order. */
    internal suspend fun applyEvent(context: ReaderContext, timeline: Timeline, event: StreamEvent) {
        withContext(Dispatchers.Default) {
            when (event.kind) {
                "delete" -> {
                    val id = ApiJson.parseToJsonElement(event.data).jsonObject["id"]?.jsonPrimitive?.content
                        ?: return@withContext
                    writing.withLock { dao.removePost(context.key, id) }
                }

                "update", "status_update" -> {
                    applyStatus(
                        context,
                        timeline,
                        ApiJson.decodeFromString(Status.serializer(), event.data),
                        event.kind == "update",
                    )
                }

                else -> Unit
            }
        }
    }

    /** Apply the server's confirmation even when Home is hidden. Stream echoes deduplicate by post id. */
    internal suspend fun published(context: ReaderContext, status: Status) {
        applyStatus(context, HomeTimeline, status, prepend = true)
    }

    /** Replaces the records of a post that the author changed, wherever the store holds it. */
    internal suspend fun edited(context: ReaderContext, status: Status) {
        applyStatus(context, HomeTimeline, status, prepend = false)
    }

    private suspend fun applyStatus(context: ReaderContext, timeline: Timeline, status: Status, prepend: Boolean) {
        val records = status.toRecords()
        val posts = records.posts.map { it.toEntity(context) }
        val authors = records.accounts.map { it.toEntity(context) }
        writing.withLock {
            accounts.writeForContext(context) {
                dao.applyStatus(context.key, timeline.apiName, posts, authors, prepend)
            }
        }
    }

    private suspend fun fetch(context: ReaderContext, timeline: Timeline, cursor: String?): Fetched {
        val retryAfter = RetryAfterRecorder()
        val result = contextClient(engine, accounts, context, retryAfter).use { client ->
            val api = TimelinesClient(client)
            val encoded = cursor?.let(::queryValue)
            when (timeline) {
                HomeTimeline -> api.getHomeTimeline(cursor = encoded)
                PublicTimeline.LOCAL -> api.getLocalTimeline(cursor = encoded)
                PublicTimeline.FEDERATED -> api.getFederatedTimeline(cursor = encoded)
            }
        }
        return when (result) {
            is NetworkResult.Success -> Fetched.Page(result.data)
            is NetworkResult.Failure -> Fetched.Failure(result.error.toFailure(retryAfter.value))
        }
    }

    private sealed interface Fetched {
        class Page(val page: StatusPage) : Fetched

        class Failure(val failure: TimelineFailure) : Fetched
    }

    companion object {
        /** The most pages a refresh follows to meet the stored order (ADR-0008 §3). */
        const val MAX_PAGES = 5

        /** The most posts the store keeps of a timeline after a launch (ADR-0008 §3). */
        const val MAX_ENTRIES = 1000

        /** The most threads the store keeps after a launch, the ones read last. */
        const val MAX_THREADS = 50
    }
}

internal fun NetworkError.toFailure(retryAfter: String?): TimelineFailure = when (this) {
    is NetworkError.Http -> when (statusCode) {
        HTTP_NOT_FOUND -> TimelineFailure.NotOffered

        HTTP_TOO_MANY_REQUESTS -> TimelineFailure.RateLimited(
            retryAfter?.let { retryAtMillis(it, System.currentTimeMillis()) },
        )

        else -> problem()?.let { TimelineFailure.Problem(it.title) } ?: TimelineFailure.Unexpected
    }

    is NetworkError.Serialization -> TimelineFailure.Unexpected

    is NetworkError.Network, is NetworkError.Unknown -> TimelineFailure.NoAnswer
}

private const val HTTP_NOT_FOUND = 404
private const val HTTP_TOO_MANY_REQUESTS = 429

/**
 * When a `Retry-After` of [value] says to try again, in milliseconds since the epoch, from [nowMillis]: a number of
 * seconds or an HTTP date (RFC 9110 §10.2.3); null when it is neither.
 */
internal fun retryAtMillis(value: String, nowMillis: Long): Long? {
    val trimmed = value.trim()
    trimmed.toLongOrNull()?.let { seconds -> return if (seconds < 0) null else nowMillis + seconds * MILLIS }
    return try {
        ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

private const val MILLIS = 1000L

private val StoreJson = storeJson()

internal fun PostRecord.toEntity(context: ReaderContext) = PostEntity(
    context = context.key,
    id = id,
    accountId = accountId,
    boostId = boostId,
    data = StoreJson.encodeToString(PostRecord.serializer(), this),
)

internal fun Account.toEntity(context: ReaderContext) =
    AccountEntity(context.key, id, StoreJson.encodeToString(Account.serializer(), this))

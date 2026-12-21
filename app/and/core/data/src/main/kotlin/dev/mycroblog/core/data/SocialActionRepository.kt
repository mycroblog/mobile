package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.ReportsClient
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.CreateReportRequest
import dev.mycroblog.core.api.models.EditStatusRequest
import dev.mycroblog.core.api.models.FollowAccountRequest
import dev.mycroblog.core.api.models.MuteAccountRequest
import dev.mycroblog.core.api.models.ReactToStatusRequest
import dev.mycroblog.core.api.models.Relationship
import dev.mycroblog.core.api.models.ReportCategory
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusMediaItem
import dev.mycroblog.core.api.models.VoteInPollRequest
import dev.mycroblog.core.data.store.ActionEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostDetailPage
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal suspend fun OutboxStorage.scheduleAction(row: ActionEntity) {
    try {
        scheduler.schedule(row.context, "action:${row.id}")
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The next launch schedules every unconfirmed request with the same key.
    }
}

class SocialActionRepository(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    database: StoreDatabase,
    private val storage: OutboxStorage,
    private val relationship: suspend (ReaderContext, Relationship) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) : SocialActions {
    private val cache = database.timelines()
    private val dao = storage.dao
    private val json = storeJson()
    private val sending = Mutex()

    override suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad = withContext(Dispatchers.IO) {
        val target = when (action.kind) {
            ActionKind.FAVOURITE, ActionKind.UNFAVOURITE -> "post:${action.id}"
            ActionKind.FOLLOW, ActionKind.UNFOLLOW -> "account:${action.id}"
            else -> null
        }
        val key = UUID.randomUUID().toString()
        if (target == null) return@withContext execute(context, action, key)
        val row = ActionEntity(context.key, target, key, json.encodeToString(action), now())
        var result: TimelineLoad = TimelineLoad.Failed(TimelineFailure.Unexpected)
        accounts.writeIfSignedIn(context) {
            dao.enqueueAction(row)
            result = TimelineLoad.Loaded
        }
        if (result == TimelineLoad.Loaded) storage.scheduleAction(row)
        result
    }

    override suspend fun details(context: ReaderContext, request: PostDetailRequest) = withContext(Dispatchers.IO) {
        val session =
            accounts.session(context) ?: return@withContext PostDetailPage(failure = TimelineFailure.Unexpected)
        val retry = RetryAfterRecorder()
        authorizedClient(engine, session, retry).use { StatusesClient(it).details(request, retry) }
    }

    override suspend fun source(context: ReaderContext, id: String): String? {
        val session = accounts.session(context) ?: return null
        return authorizedClient(engine, session).use {
            val result = StatusesClient(it).getStatusSource(UUID.fromString(id))
            (result as? NetworkResult.Success)?.data?.takeIf { source -> source.article == null }?.text
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun pending(context: ReaderContext): Flow<List<PendingAction>> = dao.actions(context.key)
        .transformLatest { rows ->
            val next = rows.filter { it.failure == null }.minByOrNull { it.createdAt }
            if (next != null && expire(next)) return@transformLatest
            emit(
                rows.map {
                    PendingAction(
                        it.id,
                        json.decodeFromString(it.action),
                        it.failure != null,
                        it.failure?.takeIf(String::isNotEmpty),
                    )
                },
            )
            if (next != null) {
                delay(next.createdAt + LIFETIME - now())
                expire(next)
            }
        }.flowOn(Dispatchers.IO)

    override suspend fun retry(context: ReaderContext, id: String) {
        val row = dao.action(id) ?: return
        if (row.context == context.key && row.failure != null) act(context, json.decodeFromString(row.action))
    }

    override suspend fun discard(context: ReaderContext, id: String) {
        dao.removeAction(context.key, id)
    }

    private suspend fun expire(row: ActionEntity): Boolean {
        if (now() < row.createdAt + LIFETIME) return false
        dao.failAction(row.id, "")
        return true
    }

    /** A replacement may arrive during the request. Its worker must run after this response. */
    suspend fun send(id: String): Boolean = sending.withLock {
        val row = dao.action(id) ?: return true
        if (row.failure != null || expire(row)) return true
        if (now() < row.retryAt) return false
        val account = accounts.accounts.first().firstOrNull { it.context.key == row.context && !it.needsSignIn }
        if (account == null) {
            dao.failAction(id, "")
            return true
        }
        val result = execute(account.context, json.decodeFromString(row.action), id, queued = true)
        if (result is TimelineLoad.Failed) {
            when (val error = result.failure) {
                TimelineFailure.NoAnswer -> return false

                is TimelineFailure.RateLimited -> {
                    error.retryAtMillis?.let { dao.delayAction(id, it) }
                    return false
                }

                else -> dao.failAction(id, (error as? TimelineFailure.Problem)?.title.orEmpty())
            }
        } else {
            dao.removeAction(row.context, id)
        }
        true
    }

    private suspend fun execute(
        context: ReaderContext,
        action: SocialAction,
        key: String,
        queued: Boolean = false,
    ): TimelineLoad {
        val session = accounts.session(context) ?: return TimelineLoad.Failed(TimelineFailure.Unexpected)
        val retryAfter = RetryAfterRecorder()
        val result = authorizedClient(engine, session, retryAfter).use { request(it, action, key) }
        when (result) {
            is NetworkResult.Failure -> {
                val error = result.error
                if (queued && error is NetworkError.Http && (error.statusCode >= 500 || error.statusCode == 408)) {
                    return TimelineLoad.Failed(TimelineFailure.NoAnswer)
                }
                return TimelineLoad.Failed(error.toFailure(retryAfter.value))
            }

            is NetworkResult.Success -> accounts.writeIfSignedIn(context) {
                when (val data = result.data) {
                    is Status -> {
                        val records = data.toRecords()
                        cache.upsertAccounts(records.accounts.map { it.toEntity(context) })
                        cache.upsertPosts(records.posts.map { it.toEntity(context) })
                    }

                    is Relationship -> relationship(context, data)

                    else -> if (action.kind == ActionKind.DELETE) cache.removePost(context.key, action.id)
                }
            }
        }
        return TimelineLoad.Loaded
    }

    private suspend fun request(client: HttpClient, action: SocialAction, key: String): NetworkResult<*> {
        val posts = StatusesClient(client)
        val people = AccountsClient(client)
        val id = UUID.fromString(action.id)
        return when (action.kind) {
            ActionKind.FAVOURITE -> posts.favouriteStatus(id, key)

            ActionKind.UNFAVOURITE -> posts.unfavouriteStatus(id, key)

            ActionKind.POLICY -> posts.setStatusInteractionPolicy(action.policyChange(), id, key)

            ActionKind.PIN -> posts.pinStatus(id, key)

            ActionKind.UNPIN -> posts.unpinStatus(id, key)

            ActionKind.MUTE_THREAD -> posts.muteStatusThread(id, key)

            ActionKind.UNMUTE_THREAD -> posts.unmuteStatusThread(id, key)

            ActionKind.REACT -> posts.reactToStatus(ReactToStatusRequest(action.text), id, key)

            ActionKind.UNREACT -> posts.unreactToStatus(id, key)

            ActionKind.REVOKE_QUOTE -> posts.revokeStatusQuoteApproval(id, UUID.fromString(action.text), key)

            ActionKind.BOOST -> posts.boostStatus(id, key)

            ActionKind.UNBOOST -> posts.unboostStatus(id, key)

            ActionKind.BOOKMARK -> posts.bookmarkStatus(id, key)

            ActionKind.UNBOOKMARK -> posts.unbookmarkStatus(id, key)

            ActionKind.FOLLOW -> people.followAccount(FollowAccountRequest(), id, key)

            ActionKind.UNFOLLOW -> people.unfollowAccount(id, key)

            ActionKind.BLOCK -> people.blockAccount(id, key)

            ActionKind.UNBLOCK -> people.unblockAccount(id, key)

            ActionKind.MUTE -> people.muteAccount(MuteAccountRequest(), id, key)

            ActionKind.UNMUTE -> people.unmuteAccount(id, key)

            ActionKind.DELETE -> posts.deleteStatus(id, key)

            ActionKind.VOTE -> posts.voteInPoll(
                VoteInPollRequest(UUID.fromString(action.pollId), LinkedHashSet(action.choices)),
                id,
                key,
            )

            ActionKind.REPORT -> ReportsClient(client).createReport(
                CreateReportRequest(
                    requireNotNull(action.accountId),
                    listOf(id),
                    ReportCategory.OTHER,
                    comment = action.text,
                ),
                key,
            )

            ActionKind.EDIT -> {
                val current = posts.getStatus(id)
                if (current is NetworkResult.Failure) return current
                val old = (current as NetworkResult.Success).data
                if ((old.omittedMediaCount ?: 0) > 0 || old.poll != null || old.article != null) {
                    return NetworkResult.Failure(NetworkError.Serialization(IllegalStateException("Incomplete source")))
                }
                val edit = EditStatusRequest(
                    action.text,
                    old.spoilerText,
                    old.sensitive,
                    old.language.takeIf(String::isNotEmpty),
                    old.mediaAttachments.map { StatusMediaItem(it.id, it.description) },
                )
                posts.editStatus(edit, id, key)
            }
        }
    }

    private companion object {
        const val LIFETIME = 24 * 60 * 60 * 1000L
    }
}

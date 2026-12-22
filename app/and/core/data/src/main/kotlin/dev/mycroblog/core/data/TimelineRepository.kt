package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.PostStateEntity
import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredTimeline
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What a timeline's screen reads from the store (ADR-0008 §1); [TimelineSync] writes it. */
@Singleton
class TimelineRepository @Inject constructor(database: StoreDatabase) : TimelineStore {
    private val dao = database.timelines()
    private val posts = DecodedCache(PostRecord.serializer())
    private val accounts = DecodedCache(Account.serializer())

    /** The posts of [timeline] in [context], newest first, as the store holds them now and whenever it changes. */
    override fun posts(context: ReaderContext, timeline: Timeline): Flow<List<TimelinePost>> =
        dao.rows(context.key, timeline.apiName).paced()
            .combine(dao.exclusions(context)) { rows, exclusions ->
                rows.mapNotNull { it.toPost(posts, accounts) }
                    .filterNot { exclusions.hides(it, timeline.place) }
                    .map(exclusions::applyTo)
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    /** Whether [timeline] in [context] was loaded, and whether it has older posts to load. */
    override fun state(context: ReaderContext, timeline: Timeline): Flow<StoredTimeline> =
        dao.observeTimeline(context.key, timeline.apiName)
            .map { StoredTimeline(it?.loaded == true, it?.nextCursor != null, it?.trimmed == true) }
            .distinctUntilChanged()

    /** The saved reading position of [timeline] in [context], or null when none was saved. */
    override suspend fun position(context: ReaderContext, timeline: Timeline): TimelinePosition? {
        val state = dao.timeline(context.key, timeline.apiName) ?: return null
        return state.anchorId?.let { TimelinePosition(it, state.anchorOffset) }
    }

    /** Saves the reading position of [timeline] in [context], once it was loaded; null forgets it. */
    override suspend fun savePosition(context: ReaderContext, timeline: Timeline, position: TimelinePosition?) {
        dao.updatePosition(context.key, timeline.apiName, position?.anchorId, position?.offset ?: 0)
    }

    /** What the reader opened of the posts of [context], by post id; a post with no entry has [PostState]'s defaults. */
    override fun postStates(context: ReaderContext): Flow<Map<String, PostState>> = dao.postStates(context.key)
        .map { states -> states.associate { it.postId to PostState(it.contentOpen, it.mediaShown) } }
        .distinctUntilChanged()

    /** Saves what the reader opened of the post [postId] in [context]. */
    override suspend fun setPostState(context: ReaderContext, postId: String, state: PostState) {
        dao.upsertPostState(PostStateEntity(context.key, postId, state.contentOpen, state.mediaShown))
    }
}

/** A change is told at once, and those within the next [PACE_MILLIS] as one, with what they come to. */
internal fun <T> Flow<T>.paced(): Flow<T> = transform {
    emit(it)
    delay(PACE_MILLIS)
}

private const val PACE_MILLIS = 100L

/** Holds the [list] in the store as long as somebody reads this. */
internal fun <T> Flow<T>.holding(lists: OpenLists, context: ReaderContext, list: String): Flow<T> = flow {
    lists.open(context, list).use { emitAll(this@holding) }
}

/** The JSON of the records in the store. */
internal fun storeJson(): Json = Json { ignoreUnknownKeys = true }

/** A record of the store, which is a cache: one that another build wrote in a way unknown here is as if not there. */
internal inline fun <reified T> Json.stored(data: String?): T? = try {
    data?.let { decodeFromString<T>(it) }
} catch (_: SerializationException) {
    null
}

/**
 * The records decoded from their JSON, kept by the JSON, so that a timeline that the store emits again decodes only
 * the records that changed.
 */
internal class DecodedCache<T : Any>(private val serializer: KSerializer<T>) {
    private val json = storeJson()
    private val decoded = object : LinkedHashMap<String, T>(MAX, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > MAX
    }

    fun decode(data: String): T? = synchronized(decoded) { decoded[data] } ?: try {
        json.decodeFromString(serializer, data).also { synchronized(decoded) { decoded[data] = it } }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        const val MAX = 2000
        const val LOAD_FACTOR = 0.75f
    }
}

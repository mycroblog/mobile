package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.StoreDatabase
import dev.mycroblog.core.data.store.TimelineRow
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredThread
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelinePost
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * What the screens of a post read from the store (ADR-0008 §1): a post, and the thread [ThreadSync] read for it. The
 * posts are the same records as the timelines' (§2).
 */
@Singleton
class ThreadRepository @Inject constructor(database: StoreDatabase) : ThreadStore {
    private val dao = database.timelines()
    private val posts = DecodedCache(PostRecord.serializer())
    private val accounts = DecodedCache(Account.serializer())

    /**
     * The post [postId] of [context] as the store holds it now and whenever it changes, or null when it holds none.
     * For a boost, the boosted post with its booster.
     */
    override fun post(context: ReaderContext, postId: String): Flow<TimelinePost?> =
        dao.postRow(context.key, postId).paced()
            .map { it?.toPost() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    /**
     * The thread of the post [postId] of [context]: the stored thread once [ThreadSync] read it, and until then the
     * post alone as its focus, when the store holds it.
     */
    override fun thread(context: ReaderContext, postId: String): Flow<StoredThread> = combine(
        dao.observeThread(context.key, postId),
        dao.threadRows(context.key, postId).paced(),
        post(context, postId),
    ) { thread, rows, post ->
        if (thread != null && rows.isNotEmpty()) {
            val entries = rows.mapNotNull { row ->
                val record = posts.decode(row.post) ?: return@mapNotNull null
                val author = accounts.decode(row.account) ?: return@mapNotNull null
                val role = ThreadRole.entries.firstOrNull { it.name == row.role } ?: return@mapNotNull null
                ThreadPost(TimelinePost(record.id, boostedBy = null, author = author, post = record), role, row.depth)
            }
            StoredThread(entries, loaded = true)
        } else {
            StoredThread(listOfNotNull(post?.let { ThreadPost(it, ThreadRole.FOCUS, depth = 0) }), loaded = false)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun TimelineRow.toPost(): TimelinePost? {
        val entry = posts.decode(post) ?: return null
        val author = accounts.decode(account) ?: return null
        val boosted = boost?.let(posts::decode)
        val boostAuthor = boostAccount?.let(accounts::decode)
        return timelinePost(entry, author, boosted) { boostAuthor?.takeIf { a -> a.id == it } }
    }
}

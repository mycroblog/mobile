package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.data.store.DraftEntity
import dev.mycroblog.core.data.store.OutboxEntity
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.engine.HttpClientEngine
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext

/** A draft is editable, a queued request is frozen. WorkManager may repeat it after any suspension point. */
class PostRepository(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    private val timelines: TimelineSync,
    private val threads: ThreadSync,
    private val storage: OutboxStorage,
    private val now: () -> Long = System::currentTimeMillis,
) : PostOutbox {
    private val dao = storage.dao
    private val json = storeJson()
    private val background = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun failedId(key: String?) = key?.takeIf { it.startsWith("unsent:") }?.substringAfter(':')

    override suspend fun load(context: ReaderContext, draftId: String?): PostDraft? {
        val failed = failedId(draftId)
        val data = if (failed == null) {
            dao.draft(context.key, draftId.orEmpty())?.draft
        } else {
            dao.post(failed)?.takeIf { it.context == context.key && it.failure != null }?.draft
        }
        return data?.let { json.decodeFromString<PostDraft>(it) }
    }

    override suspend fun save(context: ReaderContext, draftId: String?, draft: PostDraft) = edit(context) {
        val old = load(context, draftId)
        if (old == draft) return@edit
        val failed = failedId(draftId)
        if (failed == null) {
            dao.save(DraftEntity(context.key, draftId.orEmpty(), json.encodeToString(draft)))
        } else {
            check(dao.editFailed(context.key, failed, json.encodeToString(draft.copy(refusalId = null))) == 1)
        }
        old?.let { storage.removeFiles(context.key, it, draft) }
        Unit
    }

    override suspend fun discardDraft(context: ReaderContext, draftId: String?) = edit(context) {
        val draft = load(context, draftId)
        val failed = failedId(draftId)
        if (failed == null) {
            dao.discardDraft(context.key, draftId.orEmpty())
        } else if (draft != null) {
            dao.remove(context.key, failed)
        }
        draft?.let { storage.removeFiles(context.key, it) }
        Unit
    }

    override suspend fun importMedia(context: ReaderContext, uriString: String): DraftMedia = edit(context) {
        val (mime, stream) = storage.openMedia(uriString)
        storage.copy(context.key, mime, stream)
    }

    suspend fun importMedia(context: ReaderContext, mimeType: String, input: InputStream): DraftMedia =
        edit(context) { storage.copy(context.key, mimeType, input) }

    /** Serializes changes with sign-out, even when the caller's screen goes away during a confirmed send. */
    private suspend fun <T : Any> edit(context: ReaderContext, block: suspend () -> T): T = background.async {
        var result: T? = null
        accounts.writeIfSignedIn(context) { result = block() }
        checkNotNull(result) { "Account is no longer signed in" }
    }.await()

    override suspend fun enqueue(
        context: ReaderContext,
        replyId: String?,
        draft: PostDraft,
        draftId: String?,
    ): String = edit(context) {
        val id = UUID.randomUUID().toString()
        require(draft.validQuote)
        val post = OutboxEntity(id, context.key, replyId, json.encodeToString(draft), now())
        val failed = failedId(draftId)
        if (failed == null) {
            dao.enqueue(post, draftId.orEmpty())
        } else {
            check(dao.post(failed)?.let { it.failure != null && it.context == context.key } == true)
            check(dao.retry(failed, post))
        }
        schedule(post)
        id
    }

    /** Recover any committed request whose process stopped before WorkManager persisted its request. */
    suspend fun resume() {
        for (post in dao.pending()) schedule(post)
        for (action in dao.pendingActions()) storage.scheduleAction(action)
    }

    private suspend fun schedule(post: OutboxEntity) {
        if (expired(post)) return
        try {
            storage.scheduler.schedule(post.context, post.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The queue is durable. Retrying on the next launch must reuse this request.
        }
    }

    private suspend fun expired(post: OutboxEntity): Boolean {
        if (now() < post.createdAt + LIFETIME) return false
        dao.fail(post.id, PostFailure.EXPIRED.name, null)
        return true
    }

    /** The expiry timer also runs while offline, when WorkManager's network constraint prevents an attempt. */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observe(context: ReaderContext): Flow<List<OutgoingPost>> = dao.observe(context.key)
        .transformLatest { rows ->
            val pending = rows.filter { it.failure == null }
            if (pending.any { expired(it) }) return@transformLatest
            emit(
                rows.map {
                    OutgoingPost(
                        it.id,
                        it.replyId,
                        json.decodeFromString<PostDraft>(it.draft),
                        it.createdAt,
                        it.failure?.let(PostFailure::valueOf),
                        it.reason,
                    )
                },
            )
            val next = pending.minByOrNull { it.createdAt } ?: return@transformLatest
            delay(next.createdAt + LIFETIME - now())
            expired(next)
        }.flowOn(Dispatchers.IO)

    override suspend fun redraft(context: ReaderContext, replyId: String?, draft: PostDraft): String = edit(context) {
        val id = UUID.randomUUID().toString()
        dao.insert(
            OutboxEntity(id, context.key, replyId, json.encodeToString(draft), now(), failure = PostFailure.DRAFT.name),
        )
        "unsent:$id"
    }

    /** Only an explicit retry of a failed post starts a new 24-hour window. */
    override suspend fun retry(context: ReaderContext, id: String) = edit(context) {
        val old = dao.post(id)?.takeIf { it.context == context.key && it.failure != null } ?: return@edit
        if (old.failure == PostFailure.DRAFT.name) return@edit
        val post = OutboxEntity(UUID.randomUUID().toString(), old.context, old.replyId, old.draft, now())
        if (dao.retry(id, post)) schedule(post)
    }

    override suspend fun discard(context: ReaderContext, id: String) = edit(context) {
        val old = dao.post(id)?.takeIf { it.context == context.key && it.failure != null } ?: return@edit
        if (dao.remove(context.key, id) !=
            0
        ) {
            storage.removeFiles(context.key, json.decodeFromString<PostDraft>(old.draft))
        }
    }

    /** One worker attempt. False asks WorkManager for a retry with backoff. */
    suspend fun send(id: String): Boolean = withContext(Dispatchers.IO) {
        val post = dao.post(id) ?: return@withContext true
        if (post.failure != null || expired(post)) return@withContext true
        if (now() < post.retryAt) return@withContext false
        val account = accounts.accounts.first().firstOrNull { it.context.key == post.context }
        if (account == null || account.needsSignIn) {
            dao.fail(id, PostFailure.SIGN_IN.name, null)
            return@withContext true
        }
        val context = account.context
        val draft = json.decodeFromString<PostDraft>(post.draft)
        val retryAfter = RetryAfterRecorder()
        try {
            val session = accounts.session(context) ?: throw PostRefused(PostFailure.SIGN_IN)
            val status = authorizedClient(engine, session, retryAfter).use { client ->
                PostSender(client, storage, post).publish(draft) {
                    !expired(post) && dao.post(id)?.let { it.failure == null } == true
                }
            }
            // A confirmed post is no longer pending even if the disposable timeline cache cannot be written.
            dao.remove(post.context, id)
            storage.removeFiles(post.context, draft)
            if (draft.eventId == null) timelines.published(context, status)
            post.replyId?.let { threads.refresh(context, it) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: PostRefused) {
            dao.refuse(id, e.failure.name, e.reason, json.encodeToString(draft.copy(refusalId = e.decision)))
            true
        } catch (_: Exception) {
            retryAfter.value?.let { retryAtMillis(it, now()) }?.let { dao.delayRetry(id, it) }
            expired(post)
        }
    }

    private companion object {
        const val LIFETIME = 24 * 60 * 60 * 1000L
    }
}

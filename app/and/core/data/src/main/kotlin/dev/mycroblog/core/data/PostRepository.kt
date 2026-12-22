package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.data.store.DraftEntity
import dev.mycroblog.core.data.store.OutboxEntity
import dev.mycroblog.core.model.Delivery
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.engine.HttpClientEngine
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** A draft is editable, a queued request is frozen. WorkManager may repeat it after any suspension point. */
class PostRepository(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    private val timelines: TimelineSync,
    private val threads: ThreadSync,
    private val storage: OutboxStorage,
    private val drafts: DraftRepository? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : PostOutbox {
    private val dao = storage.dao
    private val json = storeJson()
    private val background = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val progress = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** The posts being sent. The system can start a transfer and a worker for the same one. */
    private val sending = ConcurrentHashMap.newKeySet<String>()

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

    override fun file(context: ReaderContext, media: DraftMedia): File? =
        storage.file(context.key, media.id).takeIf { it.exists() }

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
        delivery: Delivery,
    ): String = edit(context) {
        val id = UUID.randomUUID().toString()
        require(draft.validQuote)
        val post = OutboxEntity(
            id = id,
            context = context.key,
            replyId = replyId,
            draft = json.encodeToString(outgoing(context, draft, delivery.kind)),
            createdAt = now(),
            kind = delivery.kind.name,
            time = delivery.time,
        )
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

    /** The [draft] as it is sent: a new post always goes out with a language. */
    private suspend fun outgoing(context: ReaderContext, draft: PostDraft, kind: DeliveryKind) =
        if (kind == DeliveryKind.PUBLISH || kind == DeliveryKind.SCHEDULE) {
            draft.copy(language = accounts.newPostLanguage(context, draft.language))
        } else {
            draft
        }

    /** Recover any committed request whose process stopped before WorkManager persisted its request. */
    suspend fun resume() {
        for (post in dao.pending()) schedule(post)
        for (action in dao.pendingActions()) storage.scheduleAction(action)
    }

    private suspend fun schedule(post: OutboxEntity) {
        if (expired(post)) return
        try {
            val uploads = json.decodeFromString<Map<String, String>>(post.uploads)
            val bytes = json.decodeFromString<PostDraft>(post.draft).media
                .filter { it.remoteId == null && it.id !in uploads }
                .sumOf { storage.file(post.context, it.id).length() }
            if (bytes < TRANSFER_BYTES || !storage.scheduler.transfer(post.context, post.id, bytes)) {
                storage.scheduler.schedule(post.context, post.id)
            }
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
                        Delivery(DeliveryKind.valueOf(it.kind), it.time),
                    )
                },
            )
            val next = pending.minByOrNull { it.createdAt } ?: return@transformLatest
            delay(next.createdAt + LIFETIME - now())
            expired(next)
        }.combine(progress) { posts, sent -> posts.map { it.copy(progress = sent[it.id]) } }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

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
        val before = json.decodeFromString<PostDraft>(old.draft)
        val draft = outgoing(context, before, DeliveryKind.valueOf(old.kind))
        val post = OutboxEntity(
            id = UUID.randomUUID().toString(),
            context = old.context,
            replyId = old.replyId,
            draft = json.encodeToString(draft),
            createdAt = now(),
            kind = old.kind,
            time = old.time,
            // The draft on the server gets a language that is new to it.
            saved = old.saved && draft == before,
        )
        if (dao.retry(id, post)) schedule(post)
    }

    /** Cancels a post by its id alone, as its notification does. */
    suspend fun cancel(id: String) {
        val key = dao.post(id)?.context ?: return
        accounts.accounts.first().firstOrNull { it.context.key == key }?.let { cancel(it.context, id) }
    }

    override suspend fun cancel(context: ReaderContext, id: String) = edit(context) {
        val post = dao.post(id)?.takeIf { it.context == context.key } ?: return@edit
        if (dao.fail(post.id, PostFailure.DRAFT.name, null) == 0) return@edit
        // Past its uploads the last request may already be on its way: its answer decides whether a draft is left.
        val publishing = id in sending && progress.value[id].let { it == null || it >= 1f }
        if (!publishing) storage.scheduler.stop(post.id)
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
    suspend fun send(id: String): Boolean {
        if (!sending.add(id)) return false
        return try {
            withContext(Dispatchers.IO) { attempt(id) }
        } finally {
            sending -= id
            progress.update { it - id }
        }
    }

    /** How much of a post's attachments has been sent, for the notification of its transfer. */
    fun progress(id: String): Flow<Float?> = progress.map { it[id] }.distinctUntilChanged()

    private suspend fun attempt(id: String): Boolean {
        val post = dao.post(id) ?: return true
        if (post.failure != null || expired(post)) return true
        if (now() < post.retryAt) return false
        val account = accounts.accounts.first().firstOrNull { it.context.key == post.context }
        if (account == null || account.needsSignIn) {
            dao.fail(id, PostFailure.SIGN_IN.name, null)
            return true
        }
        if (post.kind == DeliveryKind.SCHEDULE.name && now() >= checkNotNull(post.time)) {
            dao.fail(id, PostFailure.SCHEDULE.name, null)
            return true
        }
        val context = account.context
        val draft = json.decodeFromString<PostDraft>(post.draft)
        val retryAfter = RetryAfterRecorder()
        return try {
            val session = accounts.session(context) ?: throw PostRefused(PostFailure.SIGN_IN)
            val status = try {
                authorizedClient(engine, session, retryAfter).use { client ->
                    PostSender(client, storage, post).deliver(
                        draft,
                        active = { !expired(post) && dao.post(id)?.let { it.failure == null } == true },
                        onProgress = { sent -> progress.update { it + (id to (sent * 100).toInt() / 100f) } },
                    )
                }
            } finally {
                drafts?.changed(context)
            }
            // A confirmed post is no longer pending even if the disposable timeline cache cannot be written.
            dao.remove(post.context, id)
            storage.removeFiles(post.context, draft)
            if (status != null || post.kind == DeliveryKind.DELETE_DRAFT.name) {
                draft.serverDraftId?.let { drafts?.gone(context, it) }
            }
            if (status == null) {
                updateDrafts(context)
            } else {
                if (draft.serverDraftId != null) updateDrafts(context)
                when {
                    post.kind == DeliveryKind.EDIT.name -> timelines.edited(context, status)
                    draft.eventId == null -> timelines.published(context, status)
                }
                if (post.kind != DeliveryKind.EDIT.name) post.replyId?.let { threads.published(context, it, status) }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: PostRefused) {
            dao.refuse(
                id,
                e.failure.name,
                e.reason,
                json.encodeToString(current(id, draft).copy(refusalId = e.decision)),
            )
            true
        } catch (_: Exception) {
            retryAfter.value?.let { retryAtMillis(it, now()) }?.let { dao.delayRetry(id, it) }
            expired(post)
        }
    }

    /** The draft with what the attempt learned: the server draft it saved before it was refused. */
    private suspend fun current(id: String, draft: PostDraft): PostDraft =
        dao.post(id)?.let { json.decodeFromString<PostDraft>(it.draft) } ?: draft

    /** The list reads itself again when it is opened, so a failure here has nothing to say. */
    private suspend fun updateDrafts(context: ReaderContext) {
        try {
            drafts?.refresh(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
    }

    private companion object {
        const val LIFETIME = 24 * 60 * 60 * 1000L

        /** What a worker's ten minutes are not enough for on a slow link. */
        const val TRANSFER_BYTES = 10 * 1024 * 1024L
    }
}

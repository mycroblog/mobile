package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.client.DraftsClient
import dev.mycroblog.core.api.client.EventsClient
import dev.mycroblog.core.api.client.MediaClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.ArticleCoverInput
import dev.mycroblog.core.api.models.CreateArticleRequest
import dev.mycroblog.core.api.models.CreateStatusRequest
import dev.mycroblog.core.api.models.DraftScheduleRequest
import dev.mycroblog.core.api.models.EditArticleRequest
import dev.mycroblog.core.api.models.EditStatusRequest
import dev.mycroblog.core.api.models.EventBoardPostCreate
import dev.mycroblog.core.api.models.MediaAttachment
import dev.mycroblog.core.api.models.MediaAttachmentState
import dev.mycroblog.core.api.models.MediaFocus
import dev.mycroblog.core.api.models.MediaUpdate
import dev.mycroblog.core.api.models.PollInput
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusMediaItem
import dev.mycroblog.core.api.models.StatusRejectedProblem
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.data.store.OutboxEntity
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.NO_LANGUAGE
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.chosenLanguage
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.onUpload
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.io.IOException
import java.util.UUID
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.io.asSource
import kotlinx.io.buffered

internal class PostRefused(val failure: PostFailure, val reason: String? = null, val decision: String? = null) :
    Exception()

/**
 * Takes the steps of one queued draft. The upload ids, the multipart boundaries, and the key of each step come from the
 * row, so that a new attempt, in a new process too, repeats the request whose answer was lost and never a later one.
 */
internal class PostSender(
    private val client: HttpClient,
    private val storage: OutboxStorage,
    private val post: OutboxEntity,
) {
    private val json = storeJson()
    private val uploads = json.decodeFromString<Map<String, String>>(post.uploads).toMutableMap()

    /** The post that the server has now, or null when only a draft changed. */
    suspend fun deliver(draft: PostDraft, active: suspend () -> Boolean, onProgress: (Float) -> Unit = {}): Status? {
        val kind = DeliveryKind.valueOf(post.kind)
        if (kind == DeliveryKind.DELETE_DRAFT) {
            val result = DraftsClient(
                client,
            ).deleteDraft(checkNotNull(draft.serverDraftId?.let(UUID::fromString)), post.id)
            if (((result as? NetworkResult.Failure)?.error as? NetworkError.Http)?.statusCode != 404) result.accepted()
            return null
        }
        if (!draft.validQuote) throw PostRefused(PostFailure.DRAFT)
        // Publishing an existing draft consumes it. A new post does not need one.
        val direct = kind == DeliveryKind.EDIT || (kind == DeliveryKind.PUBLISH && draft.serverDraftId == null)
        if (direct) {
            val media = media(draft, active, onProgress)
            check(active())
            return if (kind == DeliveryKind.EDIT) edit(draft, media) else publish(draft, media)
        }
        val id = if (post.saved) checkNotNull(draft.serverDraftId) else save(draft, active, onProgress)
        check(active())
        val drafts = DraftsClient(client)
        return when (kind) {
            DeliveryKind.PUBLISH -> drafts.publishDraft(UUID.fromString(id), "${post.id}:publish").accepted()

            DeliveryKind.SCHEDULE -> {
                val time = Instant.fromEpochMilliseconds(checkNotNull(post.time))
                drafts.scheduleDraft(DraftScheduleRequest(time), UUID.fromString(id), "${post.id}:schedule").accepted()
                null
            }

            else -> null
        }
    }

    private suspend fun save(draft: PostDraft, active: suspend () -> Boolean, onProgress: (Float) -> Unit): String {
        val items = media(draft, active, onProgress)
        check(active())
        val drafts = DraftClient(client)
        val result = drafts.save(
            draft.request(post.replyId, items),
            draft.serverDraftId?.let(UUID::fromString),
            draft.serverVersion,
            "${post.id}:save",
        ).accepted()
        val id = result.id.toString()
        val saved = draft.copy(serverDraftId = id, serverVersion = drafts.etag)
        storage.dao.saved(post.id, json.encodeToString(saved))
        return id
    }

    private suspend fun media(
        draft: PostDraft,
        active: suspend () -> Boolean,
        onProgress: (Float) -> Unit,
    ): List<StatusMediaItem> {
        val uploader = MediaUploader(client, storage, post.context, post.id)
        val waiting = draft.media.filter { it.remoteId == null && it.id !in uploads }
        val total = waiting.sumOf { storage.file(post.context, it.id).length() }.coerceAtLeast(1)
        var sent = 0L
        return draft.media.map { item ->
            check(active())
            val id = (item.remoteId ?: uploads[item.id])?.let(UUID::fromString) ?: run {
                val media = uploader.upload(item) { bytes ->
                    onProgress(((sent + bytes).toFloat() / total).coerceAtMost(1f))
                }
                sent += storage.file(post.context, item.id).length()
                uploads[item.id] = media.id.toString()
                storage.dao.uploaded(post.id, json.encodeToString(uploads))
                media.id
            }
            uploader.awaitReady(id, active)
            uploader.updateFocus(id, item)
            StatusMediaItem(id, item.description.ifBlank { null })
        }
    }

    private suspend fun edit(draft: PostDraft, media: List<StatusMediaItem>): Status {
        val id = UUID.fromString(checkNotNull(draft.editedPostId))
        // An edit without a language would take the account's default.
        val language = draft.language.chosenLanguage() ?: NO_LANGUAGE
        val article = draft.article
        val api = StatusesClient(client)
        return if (article != null) {
            val cover = media.singleOrNull()?.let { ArticleCoverInput(it.id, it.description) }
            val body = EditArticleRequest(
                article.title,
                article.summary,
                cover,
                draft.text,
                article.hashtags,
                language,
                draft.sensitive,
            )
            api.editArticle(body, id, post.id).accepted()
        } else {
            api.editStatus(
                EditStatusRequest(draft.text, draft.spoilerText, draft.sensitive, language, media),
                id,
                post.id,
            ).accepted()
        }
    }

    private suspend fun publish(draft: PostDraft, media: List<StatusMediaItem>): Status {
        val language = draft.language.chosenLanguage()
        val poll = draft.poll?.let { PollInput(it.options, it.seconds, it.multiple, it.hideTotals) }
        draft.eventId?.let { board ->
            val request = EventBoardPostCreate(
                text = draft.text,
                spoilerText = draft.spoilerText.ifBlank { null },
                sensitive = draft.sensitive,
                language = language,
                inReplyToId = post.replyId,
                media = media.ifEmpty { null },
                poll = poll,
            )
            return EventsClient(client).postToEventBoard(request, UUID.fromString(board), post.id).accepted()
        }
        draft.article?.let { article ->
            val request = CreateArticleRequest(
                article.title,
                article.summary.ifBlank { null },
                media.firstOrNull()?.let { ArticleCoverInput(it.id, it.description) },
                draft.text,
                article.hashtags,
                language,
                Visibility.valueOf(draft.visibility.name),
                draft.sensitive,
                draft.policy?.request(),
            )
            return StatusesClient(client).createArticle(request, post.id).accepted()
        }
        val request = CreateStatusRequest(
            poll = poll,
            quotedStatusId = draft.quotedStatusId,
            interactionPolicy = draft.policy?.request(),
            text = draft.text,
            spoilerText = draft.spoilerText.ifEmpty { null },
            sensitive = draft.sensitive,
            language = language,
            visibility = Visibility.valueOf(draft.visibility.name),
            inReplyToId = post.replyId?.let(UUID::fromString),
            media = media.ifEmpty { null },
        )
        return StatusesClient(client).createStatus(request, idempotencyKey = post.id).accepted()
    }
}

internal class MediaUploader(
    private val client: HttpClient,
    private val storage: OutboxStorage,
    private val context: String,
    private val key: String,
) {
    suspend fun updateFocus(id: UUID, media: DraftMedia) {
        val target = media.focus ?: return
        if (target == media.storedFocus) return
        val update = MediaUpdate(focus = MediaFocus(target.x, target.y))
        MediaClient(client).updateMedia(update, id, "$key:focus:$id").attached()
    }

    suspend fun awaitReady(id: UUID, active: suspend () -> Boolean) {
        val api = MediaClient(client)
        repeat(30) {
            check(active())
            when (api.getMedia(id).attached().state) {
                MediaAttachmentState.READY -> return
                MediaAttachmentState.PROCESSING -> delay(1_000)
                else -> throw PostRefused(PostFailure.MEDIA)
            }
        }
        throw IOException("Media is still processing")
    }

    /** Fabrikt omits multipart bodies. Reopen a bounded-memory source also for the client's 401 replay. */
    suspend fun upload(media: DraftMedia, onSent: (Long) -> Unit = {}): MediaAttachment {
        val file = storage.file(context, media.id)
        if (!file.isFile) throw PostRefused(PostFailure.MEDIA)
        val parts = formData {
            append("purpose", "attachment")
            val headers = Headers.build {
                append(HttpHeaders.ContentType, media.mimeType)
                append(HttpHeaders.ContentDisposition, "filename=\"attachment\"")
            }
            appendInput("file", headers, file.length()) { file.inputStream().asSource().buffered() }
        }
        val response = client.post("/api/v1/media") {
            header("Idempotency-Key", "$key:${media.id}")
            // A large file on a slow link takes as long as it takes. Only a connection that stopped moving fails.
            timeout {
                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                socketTimeoutMillis = NO_PROGRESS_MILLIS
            }
            onUpload { sent, _ -> onSent(sent) }
            setBody(MultiPartFormDataContent(parts, boundary = media.id))
        }
        if (!response.status.isSuccess()) {
            NetworkError.Http(response.status.value, response.status.description, response.bodyAsText()).refused()
        }
        return response.body()
    }

    private companion object {
        const val NO_PROGRESS_MILLIS = 2 * 60 * 1000L
    }
}

private fun <T> NetworkResult<T>.accepted(): T = when (this) {
    is NetworkResult.Success -> data
    is NetworkResult.Failure -> error.refused()
}

/** An upload the server no longer has is a failure of the attachment, not of the post. */
private fun <T> NetworkResult<T>.attached(): T = try {
    accepted()
} catch (e: PostRefused) {
    throw if (e.failure == PostFailure.GONE) PostRefused(PostFailure.MEDIA) else e
}

private fun NetworkError.refused(): Nothing {
    if (this !is NetworkError.Http) throw IOException("No confirmed answer")
    val problem = problem()
    if (statusCode >= 500 || statusCode == 408 || statusCode == 429 ||
        problem?.type?.endsWith("/idempotency-key-in-use") == true
    ) {
        throw IOException("Try again later")
    }
    val failure = when (statusCode) {
        401 -> PostFailure.SIGN_IN
        404 -> throw PostRefused(PostFailure.GONE)
        412 -> throw PostRefused(PostFailure.CONFLICT)
        else -> PostFailure.REJECTED
    }
    val title = problem?.detail ?: problem?.title ?: statusDescription
    val decision = if (statusCode == 422 && problem?.type?.endsWith("/status-rejected") == true) {
        body?.let { raw ->
            runCatching { ApiJson.decodeFromString<StatusRejectedProblem>(raw).hookDecisionId }.getOrNull()
        }
    } else {
        null
    }
    throw PostRefused(failure, title, decision)
}

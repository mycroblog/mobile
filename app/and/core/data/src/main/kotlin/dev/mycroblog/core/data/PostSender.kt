package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.client.EventsClient
import dev.mycroblog.core.api.client.MediaClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.models.ArticleCoverInput
import dev.mycroblog.core.api.models.CreateArticleRequest
import dev.mycroblog.core.api.models.CreateStatusRequest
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
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import io.ktor.client.HttpClient
import io.ktor.client.call.body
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
import kotlinx.coroutines.delay
import kotlinx.io.asSource
import kotlinx.io.buffered

internal class PostRefused(val failure: PostFailure, val reason: String? = null, val decision: String? = null) :
    Exception()

/** The upload ids and multipart boundaries are stable even when WorkManager starts in a new process. */
internal class PostSender(
    private val client: HttpClient,
    private val storage: OutboxStorage,
    private val post: OutboxEntity,
) {
    private val json = storeJson()
    private val uploads = json.decodeFromString<Map<String, String>>(post.uploads).toMutableMap()

    suspend fun publish(draft: PostDraft, active: suspend () -> Boolean): Status {
        if (!draft.validQuote) throw PostRefused(PostFailure.DRAFT)
        val uploader = MediaUploader(client, storage, post.context, post.id)
        val media = draft.media.map { item ->
            check(active())
            val id =
                item.remoteId?.let(UUID::fromString) ?: uploads[item.id]?.let(UUID::fromString)
                    ?: uploader.upload(item).id.also {
                        uploads[item.id] = it.toString()
                        storage.dao.uploaded(post.id, json.encodeToString(uploads))
                    }
            uploader.awaitReady(id, active)
            uploader.updateFocus(id, item)
            StatusMediaItem(id, item.description.ifBlank { null })
        }
        draft.eventId?.let { board ->
            val request = EventBoardPostCreate(
                text = draft.text,
                spoilerText = draft.spoilerText.ifBlank { null },
                sensitive = draft.sensitive,
                language = draft.language.trim().ifEmpty { null },
                inReplyToId = post.replyId,
                media = media.ifEmpty { null },
                poll = draft.poll?.let { PollInput(it.options, it.seconds, it.multiple, it.hideTotals) },
            )
            check(active())
            return EventsClient(client).postToEventBoard(request, UUID.fromString(board), post.id).accepted()
        }
        draft.article?.let { article ->
            val request = CreateArticleRequest(
                article.title, article.summary.ifBlank { null },
                media.firstOrNull()?.let { ArticleCoverInput(it.id, it.description) }, draft.text, article.hashtags(),
                draft.language.ifBlank {
                    null
                },
                Visibility.valueOf(draft.visibility.name), draft.sensitive, draft.policy?.request(),
            )
            check(active())
            return StatusesClient(client).createArticle(request, post.id).accepted()
        }
        val request = CreateStatusRequest(
            poll = draft.poll?.let { PollInput(it.options, it.seconds, it.multiple, it.hideTotals) },
            quotedStatusId = draft.quotedStatusId,
            interactionPolicy = draft.policy?.request(),
            text = draft.text,
            spoilerText = draft.spoilerText.ifEmpty { null },
            sensitive = draft.sensitive,
            language = draft.language.trim().ifEmpty { null },
            visibility = Visibility.valueOf(draft.visibility.name),
            inReplyToId = post.replyId?.let(UUID::fromString),
            media = media.ifEmpty { null },
        )
        check(active())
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
        MediaClient(client).updateMedia(update, id, "$key:focus:$id").accepted()
    }

    suspend fun awaitReady(id: UUID, active: suspend () -> Boolean) {
        val api = MediaClient(client)
        repeat(30) {
            check(active())
            when (api.getMedia(id).accepted().state) {
                MediaAttachmentState.READY -> return
                MediaAttachmentState.PROCESSING -> delay(1_000)
                else -> throw PostRefused(PostFailure.MEDIA)
            }
        }
        throw IOException("Media is still processing")
    }

    /** Fabrikt omits multipart bodies. Reopen a bounded-memory source also for the client's 401 replay. */
    suspend fun upload(media: DraftMedia): MediaAttachment {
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
            timeout { requestTimeoutMillis = 8 * 60 * 1000L }
            setBody(MultiPartFormDataContent(parts, boundary = media.id))
        }
        if (!response.status.isSuccess()) {
            NetworkError.Http(response.status.value, response.status.description, response.bodyAsText()).refused()
        }
        return response.body()
    }
}

private fun <T> NetworkResult<T>.accepted(): T = when (this) {
    is NetworkResult.Success -> data
    is NetworkResult.Failure -> error.refused()
}

private fun NetworkError.refused(): Nothing {
    if (this !is NetworkError.Http) throw IOException("No confirmed answer")
    val problem = problem()
    if (statusCode >= 500 || statusCode == 408 || statusCode == 429 ||
        problem?.type?.endsWith("/idempotency-key-in-use") == true
    ) {
        throw IOException("Try again later")
    }
    val failure = if (statusCode == 401) PostFailure.SIGN_IN else PostFailure.REJECTED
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

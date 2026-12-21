package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.MediaClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.models.MediaAttachment
import dev.mycroblog.core.api.models.MediaAttachmentState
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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun HttpClient.uploadAccountImage(data: ByteArray, mime: String, purpose: String): UUID {
    require(purpose in setOf("avatar", "header", "emoji") && data.isNotEmpty())
    require(mime in setOf("image/jpeg", "image/png", "image/gif", "image/webp"))
    val key = UUID.randomUUID().toString()
    val parts = formData {
        append("purpose", purpose)
        append(
            "file",
            data,
            Headers.build {
                append(HttpHeaders.ContentType, mime)
                append(HttpHeaders.ContentDisposition, "filename=\"image\"")
            },
        )
    }
    val response = post("/api/v1/media") {
        header("Idempotency-Key", key)
        timeout { requestTimeoutMillis = 90_000 }
        setBody(MultiPartFormDataContent(parts, boundary = key))
    }
    if (response.status.value != 202) {
        throw SocialFailure(
            NetworkError.Http(response.status.value, response.status.description, response.bodyAsText()),
        )
    }
    val media = response.body<MediaAttachment>()
    return withTimeoutOrNull(90_000) {
        var state = media.state
        while (state == MediaAttachmentState.PROCESSING) {
            delay(1000)
            state = MediaClient(this@uploadAccountImage).getMedia(media.id).socialResult().state
        }
        if (state != MediaAttachmentState.READY) throw IOException("Image processing failed")
        media.id
    } ?: throw IOException("Image processing timed out")
}

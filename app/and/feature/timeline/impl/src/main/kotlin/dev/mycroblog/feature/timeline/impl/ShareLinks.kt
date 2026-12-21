package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.PostVisibility
import java.net.URI
import java.net.URLDecoder

internal data class ShareLink(
    val text: String,
    val visibility: PostVisibility?,
    val reply: Boolean,
    val id: String?,
    val uri: String?,
)

/** Only the chosen account's own share page can name local ids or request resolution. */
internal fun parseShareLink(origin: String, text: String): ShareLink? = try {
    val url = URI(text.trim())
    if (url.scheme != "https" || url.rawPath != "/share" || url.rawUserInfo != null ||
        !origin.equals("https://${url.rawAuthority}", ignoreCase = true)
    ) {
        null
    } else {
        fun String.decode() = URLDecoder.decode(this, "UTF-8").trim()
        val fields = url.rawQuery.orEmpty().split('&').associate {
            it.substringBefore('=').decode() to it.substringAfter('=', "").decode()
        }
        val body = fields["text"].orEmpty()
        val title = fields["title"]?.takeUnless { body.startsWith(it) }
        val content = listOfNotNull(title, body, fields["url"]).filter { it.isNotBlank() }.joinToString("\n")
        val target = listOf("replyId", "replyUri", "quoteId", "quoteUri", "renoteId", "renoteUri")
            .firstOrNull { !fields[it].isNullOrBlank() }
        ShareLink(
            content,
            PostVisibility.entries.firstOrNull { it.name.lowercase() == fields["visibility"] },
            target?.startsWith("reply") == true,
            target?.takeIf { it.endsWith("Id") }?.let(fields::get),
            target?.takeIf { it.endsWith("Uri") }?.let(fields::get),
        )
    }
} catch (_: Exception) {
    null
}

internal fun directHandles(text: String): List<String> =
    Regex("""(?<![\w@])@[A-Za-z0-9_]+(?:@[A-Za-z0-9.-]+[A-Za-z0-9])?""").findAll(text)
        .map { it.value }.distinct().toList()

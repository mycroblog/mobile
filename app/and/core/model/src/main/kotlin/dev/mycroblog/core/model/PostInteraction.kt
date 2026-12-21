package dev.mycroblog.core.model

import kotlinx.serialization.Serializable

@Serializable
data class PostReaction(
    val name: String,
    val count: Int,
    val me: Boolean = false,
    val shortcode: String? = null,
    val domain: String? = null,
    val emoji: CustomEmoji? = null,
) {
    fun action(id: String): SocialAction? = when {
        me -> SocialAction(ActionKind.UNREACT, id)
        name.isBlank() || domain != null || '@' in name || (shortcode != null && emoji == null) -> null
        else -> SocialAction(ActionKind.REACT, id, name)
    }
}

/** One level of context only. An inaccessible source retains no identity or navigation target. */
@Serializable
data class PostQuote(
    val state: String,
    val id: String? = null,
    val author: Account? = null,
    val text: String = "",
    val mediaCount: Int = 0,
    val filter: String? = null,
    val warning: String? = null,
    val sensitive: Boolean = false,
) {
    val hidden get() = state == "muted_account" || state == "blocked_domain" ||
        filter != null || warning != null || sensitive

    companion object {
        fun from(state: String, post: PostRecord, author: Account): PostQuote {
            if (state !in setOf("accepted", "legacy", "muted_account", "blocked_domain") ||
                post.eventId != null || post.visibility == null || post.visibility == PostVisibility.DIRECT
            ) {
                return PostQuote(state)
            }
            val body = post.article?.title ?: post.content.take(3).joinToString("\n") { it.runs.plain() }
            val end = body.offsetByCodePoints(0, body.codePointCount(0, body.length).coerceAtMost(360))
            return PostQuote(
                state,
                post.id,
                author,
                if (end == body.length) body else body.substring(0, end) + "…",
                post.media.size + post.omittedMediaCount,
                post.filterLabel,
                post.contentWarning?.plain(),
                post.sensitive,
            )
        }

        private fun List<ContentRun>.plain() = joinToString("") {
            when (it) {
                is TextRun -> it.text
                is EmojiRun -> ":${it.shortcode}:"
            }
        }
    }
}

fun PostVisibility.audiences(): List<PostVisibility> = when (this) {
    PostVisibility.PUBLIC -> PostVisibility.entries
    PostVisibility.DIRECT -> listOf(PostVisibility.DIRECT)
    PostVisibility.PRIVATE -> listOf(PostVisibility.PRIVATE, PostVisibility.DIRECT)
    PostVisibility.LOCAL, PostVisibility.UNLISTED -> listOf(this, PostVisibility.PRIVATE, PostVisibility.DIRECT)
}

fun PostVisibility.narrowTo(source: PostVisibility): PostVisibility = audiences().first { it in source.audiences() }

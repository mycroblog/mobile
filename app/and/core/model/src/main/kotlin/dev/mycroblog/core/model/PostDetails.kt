package dev.mycroblog.core.model

enum class PostDetail { HISTORY, TRANSLATION, REACTIONS, QUOTES }

data class PostDetailRequest(
    val id: String,
    val detail: PostDetail,
    val language: String = "",
    val cursor: String? = null,
)

data class PostDetailEntry(
    val title: String = "",
    val body: String = "",
    val warning: String = "",
    val date: Long? = null,
    val profileId: String? = null,
    val postId: String? = null,
    val approved: Boolean = false,
    val reaction: PostReaction? = null,
)

data class PostDetailPage(
    val entries: List<PostDetailEntry> = emptyList(),
    val nextCursor: String? = null,
    val failure: TimelineFailure? = null,
)

@kotlinx.serialization.Serializable
enum class PostAudience { NOBODY, MENTIONED, FOLLOWERS, EVERYONE }

@kotlinx.serialization.Serializable
data class PostRule(val automatic: PostAudience, val manual: PostAudience? = null) {
    val wider: List<PostAudience> get() = PostAudience.entries.drop(automatic.ordinal + 1)
}

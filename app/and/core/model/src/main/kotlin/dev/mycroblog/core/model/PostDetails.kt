package dev.mycroblog.core.model

@kotlinx.serialization.Serializable
enum class PostDetail { HISTORY, TRANSLATION, REACTIONS, QUOTES }

data class PostDetailRequest(
    val id: String,
    val detail: PostDetail,
    val language: String = "",
    val cursor: String? = null,
)

data class PostDetailEntry(
    /** The title of an article as it was in an earlier version. */
    val title: String = "",
    val body: String = "",
    val warning: String = "",
    val date: Long? = null,
    /** Who reacted. */
    val account: Account? = null,
    val reaction: PostReaction? = null,
    /** A post that quotes this one, and whether its author may still take the approval back. */
    val post: TimelinePost? = null,
    val approved: Boolean = false,
    val translation: PostTranslation? = null,
)

/** The languages of a translation as BCP 47 tags, and the name of who made it. */
data class PostTranslation(val source: String, val target: String, val provider: String?)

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

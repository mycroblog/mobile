package dev.mycroblog.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * An account as the store keeps it (one record per (context, id), ADR-0008 §2) and as a post shows it: its display
 * name as runs, its handle, and its avatar.
 */
@Serializable
data class Account(
    val id: String,
    /** The display name, or the username when it is empty, or the domain when that is empty too. */
    val displayName: List<ContentRun>,
    /** `@` and `acct` (`@carol@remote.example` for a remote account), or null when `acct` is empty. */
    val handle: String?,
    /** The small avatar, or null when the account has none. */
    val avatar: String?,
    /** The custom emoji of the display name. */
    val emojis: List<CustomEmoji>,
    /** The account's page on its server. */
    val url: String?,
)

/** A kind of media attachment. A kind this app does not know is [UNKNOWN]. */
@Serializable
enum class MediaType {
    @SerialName("image")
    IMAGE,

    @SerialName("gifv")
    GIFV,

    @SerialName("video")
    VIDEO,

    @SerialName("audio")
    AUDIO,

    @SerialName("unknown")
    UNKNOWN,
}

/**
 * A media attachment as a post shows it: its preview image, its BlurHash, and its description, and the file the
 * full-screen viewer shows.
 */
@Serializable
data class Media(
    val type: MediaType,
    /** The description, the accessible label; null when the author gave none. */
    val description: String?,
    /** The moving rendition when available, otherwise the server preview. */
    val preview: String?,
    val blurhash: String?,
    /** The width over the height of the original, or null when the server does not know it. */
    val aspectRatio: Float? = null,
    /**
     * The file on this server (`url`): the large image, the animation, or the video or audio file; null when the
     * server has none.
     */
    val url: String? = null,
    /** The largest still of the medium (`variants.large`): an image, the first frame of an animation, or a poster. */
    val still: String? = null,
)

@Serializable
data class PostCounts(val replies: Int, val boosts: Int, val favourites: Int)

/**
 * A post as the store keeps it, one record per (context, id) (ADR-0008 §2), its content parsed once when it was
 * stored. A boost is a record of its own whose [boostId] names the boosted post.
 */
@Serializable
data class PostRecord(
    val id: String,
    val accountId: String,
    val boostId: String?,
    /** When it was posted, in milliseconds since the epoch. */
    val createdAt: Long,
    /** The post's page on its server. */
    val url: String?,
    /** The content warning as runs, or null when it has none. */
    val contentWarning: List<ContentRun>?,
    val content: List<ContentBlock>,
    val sensitive: Boolean,
    val media: List<Media>,
    val omittedMediaCount: Int,
    val edited: Boolean,
    val counts: PostCounts,
    /** The custom emoji of the content and the content warning. */
    val emojis: List<CustomEmoji>,
    /** Older cache records can point to additional content on the server. */
    val hasUnshownContent: Boolean = false,
    val visibility: PostVisibility? = null,
    val eventId: String? = null,
    val voiceRoom: PostVoiceRoom? = null,
    val article: Article? = null,
    val allowsBoost: Boolean = true,
    val allowsReply: Boolean = true,
    val approvalRequired: Boolean = false,
    val pendingBoost: Boolean = false,
    val pendingApproval: Boolean = false,
    val favourited: Boolean = false,
    val boosted: Boolean = false,
    val bookmarked: Boolean = false,
    val pinned: Boolean = false,
    val threadMuted: Boolean = false,
    val reaction: String? = null,
    val allowsQuote: Boolean = false,
    val quotedPostId: String? = null,
    val quoteState: String? = null,
    val rules: Map<String, PostRule> = emptyMap(),
    val poll: PostPoll? = null,
    val mentionedHandles: Map<String, String> = emptyMap(),
    /** The IDs of the accounts the server names in the post, by the addresses of their links. */
    val mentionLinks: Map<String, String> = emptyMap(),
    val filterTitles: List<String> = emptyList(),
    val language: String? = null,
    val card: PostLinkCard? = null,
    val followedTags: List<String> = emptyList(),
    val reactions: List<PostReaction> = emptyList(),
    val quote: PostQuote? = null,
    val quoteApprovalRequired: Boolean = false,
) {
    val filterLabel: String? get() = filterTitles.takeIf { it.isNotEmpty() }?.joinToString(", ")

    fun canQuote(viewerId: String?) = viewerId != null && eventId == null && allowsQuote &&
        visibility != null && visibility != PostVisibility.DIRECT &&
        (visibility != PostVisibility.PRIVATE || accountId == viewerId)

    fun canBoost(viewerId: String?) = viewerId != null && eventId == null && allowsBoost &&
        visibility != null && visibility != PostVisibility.DIRECT &&
        (visibility != PostVisibility.PRIVATE || accountId == viewerId)
}

/**
 * A post of a timeline as it is shown (`shared/fixtures/timeline-page/expected.json`): for a boost, the boosted
 * [post] by its [author], with the booster as [boostedBy]. [id] is the timeline's own entry, the boost's for a boost.
 */
@Serializable
data class TimelinePost(val id: String, val boostedBy: Account?, val author: Account, val post: PostRecord) {
    val contentWarning: List<ContentRun>? get() = post.contentWarning
    val content: List<ContentBlock> get() = post.content

    /** A content warning hides the content until the reader opens it. */
    val contentHidden: Boolean get() = post.contentWarning != null || post.filterTitles.isNotEmpty()

    /** A content warning or `sensitive` hides the media until the reader shows them. */
    val mediaHidden: Boolean get() = contentHidden || post.sensitive
    val media: List<Media> get() = post.media
    val omittedMediaCount: Int get() = post.omittedMediaCount
    val edited: Boolean get() = post.edited
    val counts: PostCounts get() = post.counts
    val createdAt: Long get() = post.createdAt

    /** Whether the post has a part this app does not show yet, which the reader can open on the server ([url]). */
    val hasUnshownContent: Boolean get() = post.hasUnshownContent

    /** The post's page on its server. */
    val url: String? get() = post.url
}

@Serializable
data class PostVoiceRoom(val id: String, val name: String, val count: Int?, val open: Boolean)

@Serializable
data class PostLinkCard(
    val url: String,
    val title: String,
    val description: String,
    val site: String,
    val image: String?,
    val alt: String?,
) {
    data class Preview(
        val title: String,
        val summary: String?,
        val site: String?,
        val thumbnail: String?,
        val banner: String?,
    )

    /** Wrap page metadata at the available width, independent of the source's indentation and line breaks. */
    fun preview(small: Boolean, hideImage: Boolean): Preview {
        fun line(value: String) = value.replace(cardWhitespace, " ").trim().ifEmpty { null }

        val visible = image?.takeIf {
            !hideImage && (it.startsWith("https://", true) || it.startsWith("http://", true))
        }
        return Preview(
            title = line(title) ?: url,
            summary = if (small) null else line(description),
            site = line(site),
            thumbnail = if (small) visible else null,
            banner = if (small) null else visible,
        )
    }
}

private val cardWhitespace = Regex("[\\s\\p{Z}\\u0085]+")

fun shouldPlayImages(systemReduced: Boolean, appReduced: Boolean, held: Boolean): Boolean =
    held || !(systemReduced || appReduced)

package dev.mycroblog.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The text of a post, a content warning or a display name, as blocks of runs (the rule of
 * `shared/fixtures/post-content/cases.json`). [PostContentParser] makes it from the server's HTML or plain text.
 */
@Serializable
data class ContentBlock(
    val type: BlockType,
    /** The runs of the block, empty only for an image and a table. */
    val runs: List<ContentRun> = emptyList(),
    /** The level of a heading, from 1 to 6. */
    val level: Int? = null,
    /** The image of an image block. */
    val image: ContentImage? = null,
    /** The rows of a table. */
    val rows: List<List<ContentCell>> = emptyList(),
) {
    /** What the block reads as: an image as its description, a table as a line for each row. */
    val plainText: String
        get() = when (type) {
            BlockType.IMAGE -> image?.description.orEmpty()
            BlockType.TABLE -> rows.joinToString("\n") { row -> row.joinToString(" · ") { it.runs.plainText() } }
            else -> runs.plainText()
        }
}

/** An image in a text, with its alternative text, or null when the author gave none. */
@Serializable
data class ContentImage(
    val url: String,
    val description: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/** A cell of a table. */
@Serializable
data class ContentCell(val header: Boolean, val runs: List<ContentRun>)

/** What the runs read as, emoji as `:shortcode:`. */
fun List<ContentRun>.plainText(): String = joinToString("") {
    when (it) {
        is TextRun -> it.text
        is EmojiRun -> ":${it.shortcode}:"
    }
}

/** What a block is: a paragraph, a heading, a quote, a code block, one item of a list, an image, or a table. */
@Serializable
enum class BlockType {
    @SerialName("paragraph")
    PARAGRAPH,

    @SerialName("quote")
    QUOTE,

    @SerialName("code")
    CODE,

    @SerialName("list_item")
    LIST_ITEM,

    @SerialName("heading")
    HEADING,

    @SerialName("image")
    IMAGE,

    @SerialName("table")
    TABLE,
}

/** A piece of a block: styled text, or a custom emoji; either may be part of a link. */
@Serializable
sealed interface ContentRun {
    /** The link this run is part of, or null. */
    val link: RunLink?
}

/** Text with its [styles], in the order of [RunStyle], and its [link]. */
@Serializable
@SerialName("text")
data class TextRun(val text: String, val styles: List<RunStyle> = emptyList(), override val link: RunLink? = null) :
    ContentRun

/** The custom emoji [shortcode] of the post's, or the account's, emoji list. */
@Serializable
@SerialName("emoji")
data class EmojiRun(val shortcode: String, override val link: RunLink? = null) : ContentRun

/** A style of a text run, declared in the order a run lists its styles. */
@Serializable
enum class RunStyle {
    @SerialName("strong")
    STRONG,

    @SerialName("emphasis")
    EMPHASIS,

    @SerialName("strikethrough")
    STRIKETHROUGH,

    @SerialName("underline")
    UNDERLINE,

    @SerialName("code")
    CODE,
}

/** A link of a run: a mention of an account, a hashtag, or any other URL, to [href]. */
@Serializable
data class RunLink(val type: LinkType, val href: String)

@Serializable
enum class LinkType {
    @SerialName("mention")
    MENTION,

    @SerialName("hashtag")
    HASHTAG,

    @SerialName("url")
    URL,
}

/** A custom emoji: its [shortcode], its image [url] (perhaps animated), and a [staticUrl] that never animates. */
@Serializable
data class CustomEmoji(val shortcode: String, val url: String, val staticUrl: String)

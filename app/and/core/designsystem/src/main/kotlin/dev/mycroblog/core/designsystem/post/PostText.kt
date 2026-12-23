package dev.mycroblog.core.designsystem.post

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.mycroblog.core.designsystem.playImages
import dev.mycroblog.core.model.BlockType
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.CustomEmoji
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.RunLink
import dev.mycroblog.core.model.RunStyle
import dev.mycroblog.core.model.TextRun
import kotlinx.coroutines.launch

/** What opens a link of the text below, when it is not simply the LocalUriHandler. */
internal val LocalOpenLink = compositionLocalOf<((RunLink) -> Unit)?> { null }

/** The colors a post's text uses for its links, quotes and code. */
internal data class PostTextColors(val link: Color, val quote: Color, val code: Color)

@Composable
internal fun postTextColors() = PostTextColors(
    link = MaterialTheme.colorScheme.primary,
    quote = MaterialTheme.colorScheme.onSurfaceVariant,
    code = MaterialTheme.colorScheme.surfaceContainerHighest,
)

/**
 * The text of [blocks] as one string: each block a paragraph of its own that takes the direction of its own words,
 * blocks apart by a blank line (list items by a line break), links as [LinkAnnotation.Url]s that open with [openLink], or
 * through the LocalUriHandler without it, and each custom emoji as inline content.
 */
internal fun postAnnotatedString(
    blocks: List<ContentBlock>,
    colors: PostTextColors,
    openLink: ((RunLink) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString {
    blocks.forEachIndexed { index, block ->
        withStyle(ParagraphStyle(textDirection = TextDirection.Content)) {
            when (block.type) {
                BlockType.PARAGRAPH -> appendRuns(block.runs, colors, openLink)

                BlockType.LIST_ITEM -> {
                    append("•\u00A0")
                    appendRuns(block.runs, colors, openLink)
                }

                BlockType.QUOTE -> withStyle(SpanStyle(color = colors.quote, fontStyle = FontStyle.Italic)) {
                    appendRuns(block.runs, colors, openLink)
                }

                BlockType.CODE -> withStyle(
                    SpanStyle(fontFamily = FontFamily.Monospace, background = colors.code),
                ) {
                    appendRuns(block.runs, colors, openLink)
                }

                BlockType.HEADING -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendRuns(block.runs, colors, openLink)
                }

                BlockType.IMAGE, BlockType.TABLE -> append(block.plainText)
            }
            // A blank line before the next block, except between the items of a list.
            val next = blocks.getOrNull(index + 1)?.type
            if (next != null && !(block.type == BlockType.LIST_ITEM && next == BlockType.LIST_ITEM)) append("\n")
        }
    }
}

/** The runs of a line such as a display name or a content warning. */
internal fun runsAnnotatedString(
    runs: List<ContentRun>,
    colors: PostTextColors,
    openLink: ((RunLink) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString { appendRuns(runs, colors, openLink) }

private fun AnnotatedString.Builder.appendRuns(
    runs: List<ContentRun>,
    colors: PostTextColors,
    openLink: ((RunLink) -> Unit)?,
) {
    runs.forEach { run ->
        val link = run.link
        if (link != null) {
            val styles = TextLinkStyles(style = SpanStyle(color = colors.link))
            val listener = openLink?.let { open -> LinkInteractionListener { open(link) } }
            withLink(LinkAnnotation.Url(link.href, styles, listener)) {
                appendRun(run)
            }
        } else {
            appendRun(run)
        }
    }
}

private fun AnnotatedString.Builder.appendRun(run: ContentRun) {
    when (run) {
        is TextRun -> withStyle(run.styles.toSpanStyle()) { append(run.text) }
        is EmojiRun -> appendInlineContent(emojiId(run.shortcode), ":${run.shortcode}:")
    }
}

private fun List<RunStyle>.toSpanStyle(): SpanStyle {
    val decorations = buildList {
        if (RunStyle.STRIKETHROUGH in this@toSpanStyle) add(TextDecoration.LineThrough)
        if (RunStyle.UNDERLINE in this@toSpanStyle) add(TextDecoration.Underline)
    }
    return SpanStyle(
        fontWeight = if (RunStyle.STRONG in this) FontWeight.Bold else null,
        fontStyle = if (RunStyle.EMPHASIS in this) FontStyle.Italic else null,
        fontFamily = if (RunStyle.CODE in this) FontFamily.Monospace else null,
        textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
    )
}

private fun emojiId(shortcode: String) = "emoji:$shortcode"

/**
 * The inline images of [emojis], at the size of the text, for those whose image has loaded: until it loads, and if it
 * cannot, the text shows the emoji's `:shortcode:`, the alternate text of its run. An animated emoji does not animate
 * while the system removes animations: its static image is shown instead.
 */
@Composable
internal fun rememberEmojiContent(emojis: List<CustomEmoji>): Map<String, InlineTextContent> {
    val animate = playImages
    val context = LocalPlatformContext.current
    val loaded = remember(emojis) { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(emojis, animate) {
        emojis.forEach { emoji ->
            launch {
                val request = ImageRequest.Builder(context).data(emoji.imageUrl(animate)).build()
                val result = SingletonImageLoader.get(context).execute(request)
                if (result is SuccessResult) loaded[emoji.shortcode] = true
            }
        }
    }
    return emojis.filter { loaded[it.shortcode] == true }.associate { emoji ->
        emojiId(emoji.shortcode) to InlineTextContent(Placeholder(1.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
            // The text's alternate ":shortcode:" describes the emoji to accessibility services.
            dev.mycroblog.core.designsystem.MotionImage(
                model = emoji.url,
                still = emoji.staticUrl,
                contentDescription = null,
            )
        }
    }
}

private fun CustomEmoji.imageUrl(animate: Boolean) = if (animate) url else staticUrl

/** A line of runs with their emoji, such as a display name, cut to [maxLines]. */
@Composable
fun RunsText(
    runs: List<ContentRun>,
    emojis: List<CustomEmoji>,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
) {
    val colors = postTextColors()
    val openLink = LocalOpenLink.current
    val text = remember(runs, colors, openLink) { runsAnnotatedString(runs, colors, openLink) }
    Text(
        text = text,
        modifier = modifier,
        // A name or a warning takes the direction of its own words.
        style = style.copy(textDirection = TextDirection.Content),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        inlineContent = rememberEmojiContent(emojis),
    )
}

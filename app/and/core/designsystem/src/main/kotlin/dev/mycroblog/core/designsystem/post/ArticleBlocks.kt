package dev.mycroblog.core.designsystem.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.R
import dev.mycroblog.core.model.BlockType
import dev.mycroblog.core.model.ContentBlock
import dev.mycroblog.core.model.ContentCell
import dev.mycroblog.core.model.ContentImage
import dev.mycroblog.core.model.CustomEmoji

/** The body of an article, a tap on whose images calls [onOpenImage]. */
@Composable
fun ArticleBlocks(
    blocks: List<ContentBlock>,
    emojis: List<CustomEmoji>,
    modifier: Modifier = Modifier,
    onOpenImage: ((ContentImage) -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { block ->
            val image = block.image
            when {
                image != null -> ArticleImage(image, onOpenImage)

                block.type == BlockType.TABLE -> ArticleTable(block.rows, emojis)

                block.type == BlockType.HEADING -> RunsText(
                    block.runs,
                    emojis,
                    Modifier.semantics { heading() },
                    headingStyle(block.level),
                )

                else -> BlocksText(listOf(block), emojis, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** The title of the article is above all of these. */
@Composable
private fun headingStyle(level: Int?): TextStyle = when (level) {
    1, 2 -> MaterialTheme.typography.titleLarge
    3 -> MaterialTheme.typography.titleMedium
    else -> MaterialTheme.typography.titleSmall
}.copy(fontWeight = FontWeight.Bold)

@Composable
private fun ArticleImage(image: ContentImage, onOpen: ((ContentImage) -> Unit)?) {
    val width = image.width
    val height = image.height
    val ratio =
        if (width != null && height != null) (width.toFloat() / height).coerceIn(MIN_RATIO, MAX_RATIO) else null
    val kind = stringResource(R.string.post_media_image)
    MotionImage(
        model = image.url,
        contentDescription = image.description?.let { stringResource(R.string.post_media_described, kind, it) } ?: kind,
        modifier = Modifier
            // A portrait shows whole, narrower than a wide column, so that it is not higher than a window.
            .then(if (ratio == null) Modifier else Modifier.widthIn(max = maxOf(PHONE_WIDTH, TALL * ratio)))
            .fillMaxWidth()
            // Its place is kept before it loads, so that the text under it stays where it is read.
            .then(
                if (ratio != null) {
                    Modifier.aspectRatio(ratio)
                } else {
                    Modifier.heightIn(max = MAX_HEIGHT)
                },
            )
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (onOpen != null) {
                    Modifier.clickable(onClickLabel = stringResource(R.string.post_open_media)) { onOpen(image) }
                } else {
                    Modifier
                },
            ),
    )
}

// What an author writes has no limits, and Compose cannot measure a side of more than 262,142 pixels.
private const val MIN_RATIO = 0.1f
private const val MAX_RATIO = 10f
private val MAX_HEIGHT = 4000.dp
private val PHONE_WIDTH = 420.dp
private val TALL = 640.dp
private val MAX_WIDTH = 20_000.dp

/** A table whose columns share the width, and which scrolls sideways when they would be too narrow to read. */
@Composable
private fun ArticleTable(rows: List<List<ContentCell>>, emojis: List<CustomEmoji>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = rows.maxOf { it.size }
        val column = maxOf(maxWidth / columns, 120.dp)
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            rows.forEach { row ->
                Row {
                    row.forEach { cell ->
                        RunsText(
                            cell.runs,
                            emojis,
                            Modifier.width(column).padding(vertical = 8.dp).padding(end = 12.dp),
                            MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (cell.header) FontWeight.Bold else null,
                            ),
                        )
                    }
                }
                HorizontalDivider(Modifier.width(minOf(column * columns, MAX_WIDTH)))
            }
        }
    }
}

package dev.mycroblog.core.social

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.mycroblog.core.model.EmojiChoice
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

/** The picture of a cell. Only the drawing reads it, so that a picture that comes in composes nothing again. */
private class CellPicture(val ready: ImageBitmap?) {
    var bitmap by mutableStateOf(ready)
}

/** Draws [choice] in the middle, in the form [shown], once its picture is at hand. */
@Composable
internal fun Modifier.emoji(
    pictures: EmojiPictures,
    choice: EmojiChoice,
    shown: String,
    calm: StateFlow<Boolean> = CALM,
): Modifier {
    val size = with(LocalDensity.current) { PICTURE.roundToPx() }
    val picture = remember(pictures, choice, shown, size) { CellPicture(pictures.ready(choice, shown, size)) }
    if (picture.ready == null) {
        LaunchedEffect(picture) { picture.bitmap = pictures.load(choice, shown, size, calm) }
    }
    val waiting = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    return drawBehind {
        val bitmap = picture.bitmap
        if (bitmap != null) {
            drawInMiddle(bitmap, size)
        } else if (choice.image != null) {
            drawWaiting(waiting, size.toFloat())
        }
    }
}

private fun DrawScope.drawInMiddle(bitmap: ImageBitmap, size: Int) {
    val scale = min(size.toFloat() / bitmap.width, size.toFloat() / bitmap.height)
    val width = (bitmap.width * scale).roundToInt()
    val height = (bitmap.height * scale).roundToInt()
    drawImage(
        bitmap,
        dstOffset = IntOffset(
            ((this.size.width - width) / 2).roundToInt(),
            ((this.size.height - height) / 2).roundToInt(),
        ),
        dstSize = IntSize(width, height),
        filterQuality = FilterQuality.Medium,
    )
}

private fun DrawScope.drawWaiting(color: Color, side: Float) = drawRoundRect(
    color,
    Offset((size.width - side) / 2, (size.height - side) / 2),
    Size(side, side),
    CornerRadius(side / 4),
)

/**
 * One emoji of a grid in the form [shown]. A long press offers its other tones for this once.
 *
 * All cells of a grid are of one size and take the same [select], so that a scroll composes only those that come in.
 */
@Composable
internal fun EmojiCell(
    choice: EmojiChoice,
    shown: String,
    pictures: EmojiPictures,
    calm: StateFlow<Boolean>,
    select: (EmojiChoice, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var choosing by remember(choice) { mutableStateOf(false) }
    Box(
        modifier.fillMaxWidth().height(CELL).clip(MaterialTheme.shapes.small)
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = if (choice.tones.isEmpty()) null else stringResource(R.string.emoji_tone),
                onLongClick = if (choice.tones.isEmpty()) null else ({ choosing = true }),
            ) { select(choice, shown) }
            .semantics { contentDescription = choice.name }
            .emoji(pictures, choice, shown, calm),
    ) {
        if (choosing) {
            Tones(choice, shown, pictures, { choosing = false }) {
                choosing = false
                select(choice, choice.toned(it))
            }
        }
    }
}

/** The six forms of [choice] over what opened them, the one [shown] marked. */
@Composable
internal fun Tones(
    choice: EmojiChoice,
    shown: String,
    pictures: EmojiPictures,
    close: () -> Unit,
    pick: (Int) -> Unit,
) {
    Popup(remember { AboveAnchor }, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 6.dp) {
            Row(Modifier.padding(4.dp).selectableGroup()) {
                TONES.forEachIndexed { tone, name ->
                    val form = choice.toned(tone)
                    val label = stringResource(name)
                    Box(
                        Modifier.size(CELL).clip(MaterialTheme.shapes.medium)
                            .background(
                                if (form == shown) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            )
                            .selectable(form == shown, role = Role.RadioButton) { pick(tone) }
                            .semantics { contentDescription = label }
                            .testTag("tone-$tone")
                            .emoji(pictures, choice, form),
                    )
                }
            }
        }
    }
}

/** Above the emoji as far as the window has room, below it otherwise. */
private object AboveAnchor : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val left = anchorBounds.center.x - popupContentSize.width / 2
        val above = anchorBounds.top - popupContentSize.height
        return IntOffset(
            left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            if (above >= 0) above else anchorBounds.bottom,
        )
    }
}

@Composable
internal fun EmojiHeading(text: String, ground: Color) {
    Text(
        text,
        Modifier.fillMaxWidth().background(ground).heightIn(min = 40.dp).wrapContentHeight()
            .padding(horizontal = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
    )
}

/** The names of the tones, none first. */
internal val TONES = listOf(
    R.string.emoji_tone_none,
    R.string.emoji_tone_light,
    R.string.emoji_tone_medium_light,
    R.string.emoji_tone_medium,
    R.string.emoji_tone_medium_dark,
    R.string.emoji_tone_dark,
)
internal val CELL = 48.dp
private val PICTURE = 32.dp

package dev.mycroblog.core.designsystem

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp

/** The widest that what is read runs, in one column in the middle of a wider window (ADR-0010 §4). */
val ReadingWidth = 640.dp

/** The content of a screen in the reading column. After a scroll modifier, the whole width still scrolls. */
fun Modifier.readingColumn(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = ReadingWidth)
    .fillMaxWidth()

/** A list whose items run in the reading column, while the whole width scrolls it. */
@Composable
fun ReadingList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit,
) {
    val padding = remember(contentPadding) { ReadingPadding(contentPadding) }
    // A scroll, and a touch anywhere else in the list, closes the row whose actions a swipe revealed.
    val revealed = remember { RevealedRow() }
    LaunchedEffect(state, revealed) {
        snapshotFlow { state.isScrollInProgress }.collect { scrolling -> if (scrolling) revealed.id = null }
    }
    CompositionLocalProvider(LocalRevealedRow provides revealed) {
        LazyColumn(
            modifier = modifier.layout { measurable, constraints ->
                // Known before the list is measured, which is when it reads its padding.
                padding.side = if (constraints.hasBoundedWidth) sideOf(constraints.maxWidth.toDp()) else 0.dp
                val list = measurable.measure(constraints)
                layout(list.width, list.height) { list.place(0, 0) }
            }.closingRevealed(revealed),
            state = state,
            contentPadding = padding,
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}

/**
 * The one row of a list whose actions a swipe revealed, by its [id]. Revealing another row, a touch anywhere else in
 * the list, or a scroll of the list closes it.
 */
@Stable
class RevealedRow {
    var id: String? by mutableStateOf(null)

    /** The row that the touch going on started on, which the row says itself. */
    internal var touched: String? = null

    /** The touch going on closed the revealed row. That is all a tap of it does to the row it is on. */
    var closing: Boolean = false
        internal set
}

/**
 * Has a touch that starts anywhere in the list but on its revealed row close that row. The touch is left to what it is
 * on: a scroll, a link or a button still takes it.
 */
private fun Modifier.closingRevealed(rows: RevealedRow): Modifier = pointerInput(rows) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        rows.touched = null
        // The rows are told of a touch after the list and before its main pass: by then the one it is on has said so.
        awaitPointerEvent(PointerEventPass.Main)
        rows.closing = rows.id != null && rows.touched != rows.id
        if (rows.closing) rows.id = null
    }
}

/** The revealed row of the list around a row. A row outside of a list keeps its own. */
val LocalRevealedRow = staticCompositionLocalOf<RevealedRow?> { null }

private fun sideOf(width: Dp): Dp = ((width - ReadingWidth) / 2).coerceAtLeast(0.dp)

private class ReadingPadding(private val content: PaddingValues) : PaddingValues {
    /** The room on each side of the column. A list of another width is measured again, so nothing observes it. */
    var side: Dp = 0.dp

    override fun calculateLeftPadding(layoutDirection: LayoutDirection) =
        side + content.calculateLeftPadding(layoutDirection)

    override fun calculateRightPadding(layoutDirection: LayoutDirection) =
        side + content.calculateRightPadding(layoutDirection)

    override fun calculateTopPadding() = content.calculateTopPadding()

    override fun calculateBottomPadding() = content.calculateBottomPadding()
}

/**
 * Puts the floating button of a Scaffold next to the reading column where there is room for it, and at the end of the
 * window otherwise.
 */
fun Modifier.besideReading(): Modifier = layout { measurable, constraints ->
    val button = measurable.measure(constraints)
    // The Scaffold keeps ButtonMargin between the end of the window and what it is given.
    val room = if (constraints.hasBoundedWidth) {
        (sideOf(constraints.maxWidth.toDp()) - ButtonMargin * 2).roundToPx()
    } else {
        0
    }
    layout(maxOf(button.width, room), button.height) { button.placeRelative(0, 0) }
}

private val ButtonMargin = 16.dp

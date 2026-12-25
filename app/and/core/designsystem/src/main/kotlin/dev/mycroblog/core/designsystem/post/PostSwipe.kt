package dev.mycroblog.core.designsystem.post

import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ActionMenu
import dev.mycroblog.core.designsystem.LocalReduceMotion
import dev.mycroblog.core.designsystem.LocalRevealedRow
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.R
import dev.mycroblog.core.designsystem.RevealedRow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * An action of a post as a row offers it, named by its [key]. One that is [active] was done and undoes it. One that the
 * post does not allow keeps its place, dimmed.
 */
class RowAction(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val active: Boolean = false,
    val allowed: Boolean = true,
    val onClick: () -> Unit,
)

/** What the reader did with a post, which a compact row marks beside its time. */
enum class PostMark(internal val key: String, internal val icon: ImageVector, internal val label: Int) {
    BOOSTED("boosted", Icons.Outlined.Repeat, R.string.post_mark_boosted),
    FAVOURITED("favourited", Icons.Filled.Star, R.string.post_mark_favourited),
    BOOKMARKED("bookmarked", Icons.Filled.Bookmark, R.string.post_mark_bookmarked),
    REACTED("reacted", Icons.Outlined.AddReaction, R.string.post_mark_reacted),
}

/**
 * The actions of a compact post (#246), which has no row of them. A swipe towards the start reveals the [trailing]
 * ones, and a swipe towards the end the [leading] ones and the button of the [menu], which a long press opens too. The
 * reader reveals them, then taps one: no swipe performs any. The [marks] stand beside the time of the post.
 */
class PostSwipe(
    val trailing: List<RowAction>,
    val leading: List<RowAction>,
    val menu: List<List<MenuAction>>,
    val marks: List<PostMark>,
)

/** The actions of a compact post for accessibility services, which reach them without a swipe. */
internal class RowSemantics(val actions: List<CustomAccessibilityAction>, val menu: String?, val openMenu: () -> Unit)

internal fun SemanticsPropertyReceiver.offer(row: RowSemantics?) {
    if (row == null) return
    if (row.actions.isNotEmpty()) customActions = row.actions
    row.menu?.let { label ->
        onLongClick(label) {
            row.openMenu()
            true
        }
    }
}

/** Whether the touch on a row began while another row was revealed: it closes that one, and its tap does no more. */
internal class TouchElsewhere {
    var closed = false
}

/** Has a touch that starts on the row [id] close the revealed row of the list when that is another one. */
internal fun Modifier.closingRevealed(rows: RevealedRow?, id: String, touch: TouchElsewhere): Modifier =
    if (rows == null) {
        this
    } else {
        pointerInput(rows, id) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touch.closed = rows.id != null && rows.id != id
                if (touch.closed) rows.id = null
            }
        }
    }

/** What a swipe revealed of a row. */
private enum class Reveal { Trailing, Closed, Leading }

/** How far the row is moved towards its end, in pixels; nothing before it is laid out. */
private val AnchoredDraggableState<Reveal>.shift: Float get() = offset.takeUnless { it.isNaN() } ?: 0f

/**
 * The row of the compact post [id], which a swipe moves aside to reveal the actions of [swipe]. Its [content] takes
 * the modifier that moves it, what to do on a tap and, where it has a menu, on a long press at a point of it, and what
 * accessibility services offer of it. A tap on the revealed row closes it and does not open the post ([onOpen]).
 */
@Composable
internal fun SwipeRow(
    id: String,
    swipe: PostSwipe,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier, onTap: () -> Unit, onLongPress: ((Offset) -> Unit)?, RowSemantics) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reduce by rememberUpdatedState(LocalReduceMotion.current)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rows = LocalRevealedRow.current ?: remember { RevealedRow() }
    val touch = remember { TouchElsewhere() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var menuOpen by remember(id) { mutableStateOf(false) }
    var menuAt by remember(id) { mutableStateOf(IntOffset.Zero) }
    val hasMenu = swipe.menu.any { it.isNotEmpty() }

    val leadingCount = swipe.leading.size + 1
    val (leadingWidth, trailingWidth) = with(LocalDensity.current) {
        (ActionWidth * leadingCount).toPx() to (ActionWidth * swipe.trailing.size).toPx()
    }
    val state = remember(id, leadingWidth, trailingWidth) {
        AnchoredDraggableState(
            Reveal.Closed,
            DraggableAnchors {
                Reveal.Trailing at -trailingWidth
                Reveal.Closed at 0f
                Reveal.Leading at leadingWidth
            },
        )
    }
    val close: () -> Unit = {
        scope.launch { if (reduce) state.snapTo(Reveal.Closed) else state.animateTo(Reveal.Closed) }
    }
    // From the left edge of the row, whichever side the layout starts from. Without a point, the menu opens where its
    // button is revealed.
    val openMenu: (Offset?) -> Unit = { point ->
        if (hasMenu) {
            val button = leadingWidth * (leadingCount - 0.5f) / leadingCount
            menuAt = if (point != null) {
                IntOffset((point.x + if (rtl) -state.shift else state.shift).roundToInt(), point.y.roundToInt())
            } else {
                IntOffset((if (rtl) size.width - button else button).roundToInt(), size.height / 2)
            }
            menuOpen = true
        }
    }
    val more = RowAction(
        key = "more",
        label = stringResource(R.string.menu_more),
        icon = Icons.Filled.MoreHoriz,
        allowed = hasMenu,
        onClick = { openMenu(null) },
    )
    val leading = swipe.leading + more

    // Only one row of a list is revealed.
    val drags = remember(state) { MutableInteractionSource() }
    LaunchedEffect(drags, rows, id) {
        drags.interactions.collect { if (it is DragInteraction.Start) rows.id = id }
    }
    LaunchedEffect(state, rows, id) {
        snapshotFlow { state.shift != 0f }.collect { moved ->
            if (moved) {
                rows.id = id
            } else if (rows.id == id) {
                rows.id = null
            }
        }
    }
    LaunchedEffect(state, rows, id) {
        snapshotFlow { rows.id }.collect { revealed ->
            if (revealed != id && state.shift != 0f) {
                if (reduce) state.snapTo(Reveal.Closed) else state.animateTo(Reveal.Closed)
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.settledValue }.collect {
            if (it != Reveal.Closed) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        }
    }

    // What is not revealed is not composed, so that accessibility services do not find it.
    val side by remember(state) {
        derivedStateOf {
            val shift = state.shift
            if (shift > 0f) {
                Reveal.Leading
            } else if (shift < 0f) {
                Reveal.Trailing
            } else {
                Reveal.Closed
            }
        }
    }
    val act: (RowAction) -> Unit = { action ->
        close()
        action.onClick()
    }
    val longPress: (Offset) -> Unit = { point ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        openMenu(point)
        close()
    }
    val row = RowSemantics(
        actions = (swipe.trailing + leading).filter { it.allowed }.map { action ->
            CustomAccessibilityAction(action.label) {
                act(action)
                true
            }
        },
        menu = more.label.takeIf { hasMenu },
        openMenu = { openMenu(null) },
    )
    Box(
        modifier
            .clipToBounds()
            .testTag("compact-post-$id")
            .onSizeChanged { size = it }
            .closingRevealed(rows, id, touch)
            .anchoredDraggable(
                state = state,
                orientation = Orientation.Horizontal,
                interactionSource = drags,
                flingBehavior = AnchoredDraggableDefaults.flingBehavior(
                    state,
                    animationSpec = if (reduce) snap() else AnchoredDraggableDefaults.SnapAnimationSpec,
                ),
            ),
    ) {
        // Each side follows the edge of the row that it comes out of.
        when (side) {
            Reveal.Leading -> Strip(leading, id, Alignment.CenterStart, act) {
                IntOffset((state.shift - leadingWidth).roundToInt(), 0)
            }

            Reveal.Trailing -> Strip(swipe.trailing, id, Alignment.CenterEnd, act) {
                IntOffset((state.shift + trailingWidth).roundToInt(), 0)
            }

            Reveal.Closed -> Unit
        }
        content(
            Modifier.offset { IntOffset(state.shift.roundToInt(), 0) },
            {
                when {
                    touch.closed -> Unit
                    state.shift != 0f -> close()
                    else -> onOpen?.invoke()
                }
            },
            longPress.takeIf { hasMenu },
            row,
        )
        // The menu opens at the point of the long press, or at its button.
        Box(Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { menuAt }.size(0.dp)) {
            ActionMenu(menuOpen, swipe.menu) { menuOpen = false }
        }
    }
}

/** The [actions] of one side of a row, beside the edge that [shift] follows. */
@Composable
private fun BoxScope.Strip(
    actions: List<RowAction>,
    id: String,
    edge: Alignment,
    act: (RowAction) -> Unit,
    shift: () -> IntOffset,
) {
    Box(Modifier.matchParentSize().offset { shift() }, contentAlignment = edge) {
        Row(Modifier.fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            actions.forEach { action -> StripAction(action, id) { act(action) } }
        }
    }
}

@Composable
private fun StripAction(action: RowAction, id: String, onClick: () -> Unit) {
    Box(
        Modifier.width(ActionWidth).fillMaxHeight()
            .testTag("swipe-${action.key}-$id")
            .clickable(enabled = action.allowed, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = action.label
                if (action.active) selected = true
            }
            .alpha(if (action.allowed) 1f else DIMMED),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            action.icon,
            contentDescription = null,
            tint = if (action.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What the reader did with the post [id], beside its time. */
@Composable
internal fun Marks(marks: List<PostMark>, id: String) {
    marks.forEach { mark ->
        Icon(
            mark.icon,
            contentDescription = stringResource(mark.label),
            modifier = Modifier.size(14.dp).testTag("mark-${mark.key}-$id"),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

/** The width of a revealed action, which is wider than the 48 dp of a touch target. */
private val ActionWidth = 56.dp

private const val DIMMED = 0.38f

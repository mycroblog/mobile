package dev.mycroblog.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

private typealias RowDialogContent = @Composable (close: () -> Unit) -> Unit

/**
 * What the rows of a screen opened over it: their menus, and one sheet or dialog. The screen presents it and not the
 * row, so that it stays, with what the reader entered, when the row moves, changes or leaves the list.
 */
@Stable
class RowDialogs internal constructor(shown: MutableState<String?>) {
    internal var name by shown
        private set
    internal var content by mutableStateOf<RowDialogContent?>(null)
        private set
    private var menus by mutableIntStateOf(0)

    /** Something is open, and the list below it must not scroll by itself. */
    val busy: Boolean get() = menus > 0 || (name != null && content != null)

    internal fun show(name: String, content: RowDialogContent) {
        this.name = name
        this.content = content
    }

    /** The row has something newer to show in the open dialog, or is there again after the screen was made again. */
    internal fun update(name: String, content: RowDialogContent) {
        if (this.name == name) this.content = content
    }

    internal fun close() {
        name = null
        content = null
    }

    @Composable
    internal fun HoldMenu() = DisposableEffect(this) {
        menus++
        onDispose { menus-- }
    }
}

val LocalRowDialogs = staticCompositionLocalOf<RowDialogs?> { null }

/** A screen [content], and over it what its rows open. */
@Composable
fun RowDialogHost(content: @Composable () -> Unit) {
    val shown = rememberSaveable { mutableStateOf<String?>(null) }
    val dialogs = remember(shown) { RowDialogs(shown) }
    CompositionLocalProvider(LocalRowDialogs provides dialogs) {
        content()
        val name = dialogs.name
        val dialog = dialogs.content
        if (name != null && dialog != null) key(name) { dialog(dialogs::close) }
    }
}

/**
 * Opens [content], a sheet or dialog of a row, over the screen. Its [name] tells what it is about, such as the ID of a
 * post, and never which row it was opened from.
 */
@Composable
fun rememberRowDialog(name: String, content: @Composable (close: () -> Unit) -> Unit): () -> Unit {
    val dialogs = checkNotNull(LocalRowDialogs.current) { "The screen has no RowDialogHost" }
    val current by rememberUpdatedState(content)
    SideEffect { dialogs.update(name, content) }
    return remember(dialogs, name) { { dialogs.show(name, current) } }
}

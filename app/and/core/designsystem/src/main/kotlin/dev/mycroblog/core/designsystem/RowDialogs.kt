package dev.mycroblog.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

private typealias RowDialogContent = @Composable (about: String, close: () -> Unit) -> Unit

/** A sheet or dialog that rows open, and what they tell it: enough to show it without the row. */
class RowDialogKind<T>(val name: String, val serializer: KSerializer<T>)

inline fun <reified T> rowDialogKind(name: String) = RowDialogKind<T>(name, serializer())

/**
 * What the rows of a screen opened over it: their menus, and one sheet or dialog. The screen presents it and not the
 * row, so that it stays, with what the reader entered, when the row moves, changes or leaves the list, and when the
 * screen is made again.
 */
@Stable
class RowDialogs internal constructor(open: Pair<String, String>?) {
    /** The name of the kind that is open, and what it is about as JSON. */
    internal var shown by mutableStateOf(open)
        private set
    internal val kinds = mutableStateMapOf<String, State<RowDialogContent>>()
    private var menus by mutableIntStateOf(0)

    /** Something is open, and the list below it must not scroll by itself. */
    val busy: Boolean get() = menus > 0 || shown != null

    fun <T> open(kind: RowDialogKind<T>, about: T) {
        shown = kind.name to Json.encodeToString(kind.serializer, about)
    }

    internal fun close() {
        shown = null
    }

    @Composable
    internal fun HoldMenu() = DisposableEffect(this) {
        menus++
        onDispose { menus-- }
    }

    internal companion object {
        val saver = Saver<RowDialogs, ArrayList<String>>(
            save = { dialogs -> dialogs.shown?.let { arrayListOf(it.first, it.second) } },
            restore = { RowDialogs(it[0] to it[1]) },
        )
    }
}

val LocalRowDialogs = staticCompositionLocalOf<RowDialogs?> { null }

@Composable
fun rowDialogs(): RowDialogs = checkNotNull(LocalRowDialogs.current) { "The screen has no RowDialogHost" }

/** A screen [content], and over it what its rows open. */
@Composable
fun RowDialogHost(content: @Composable () -> Unit) {
    val dialogs = rememberSaveable(saver = RowDialogs.saver) { RowDialogs(null) }
    CompositionLocalProvider(LocalRowDialogs provides dialogs) {
        content()
        dialogs.shown?.let { (kind, about) ->
            key(kind, about) { dialogs.kinds[kind]?.value?.invoke(about, dialogs::close) }
        }
    }
}

/** How this screen shows [kind] when one of its rows opens it. It belongs to the screen, outside of its lists. */
@Composable
fun <T> RowDialog(kind: RowDialogKind<T>, content: @Composable (about: T, close: () -> Unit) -> Unit) {
    val dialogs = rowDialogs()
    val current = rememberUpdatedState<RowDialogContent> { json, close ->
        content(remember(json) { Json.decodeFromString(kind.serializer, json) }, close)
    }
    DisposableEffect(dialogs, kind) {
        dialogs.kinds[kind.name] = current
        onDispose { if (dialogs.kinds[kind.name] === current) dialogs.kinds -= kind.name }
    }
}

/** A kind of [RowDialog] about an entry that the screen finds by its ID with [find]; one that is gone asks nothing. */
@Composable
fun <T : Any> RowDialog(
    kind: RowDialogKind<String>,
    loaded: Boolean,
    find: (id: String) -> T?,
    content: @Composable (entry: T, close: () -> Unit) -> Unit,
) = RowDialog(kind) { id, close ->
    val entry = find(id)
    if (entry != null) {
        content(entry, close)
    } else if (loaded) {
        DisposableEffect(Unit) {
            close()
            onDispose {}
        }
    }
}

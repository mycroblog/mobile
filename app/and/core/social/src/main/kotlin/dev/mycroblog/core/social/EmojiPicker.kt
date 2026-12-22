package dev.mycroblog.core.social

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import android.view.ContextThemeWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

@HiltViewModel
internal class EmojiModel @Inject constructor(val source: ComposerSource) : ViewModel()

private fun String.isSingleEmoji(): Boolean {
    if (isBlank() || length > 130 || !UCharacter.hasBinaryProperty(codePointAt(0), UProperty.EMOJI)) return false
    if (length == 1 && first().code < 128) return false
    return BreakIterator.getCharacterInstance().apply { setText(this@isSingleEmoji) }.next() == length
}

/** The emoji of one code point with their Unicode names, which are in English. The picker shows all the others. */
private val named: List<Pair<String, String>> by lazy {
    (0x2600..0x1FAFF).filter { UCharacter.hasBinaryProperty(it, UProperty.EMOJI_PRESENTATION) }
        .filterNot { UCharacter.hasBinaryProperty(it, UProperty.REGIONAL_INDICATOR) }
        .map { String(Character.toChars(it)) to Character.getName(it).orEmpty() }
}

/** The room can resolve reactions without opening the picker or fetching the list per participant. */
class EmojiCatalog internal constructor() {
    internal var custom by mutableStateOf(emptyList<PickerEmoji>())
        private set
    internal var loaded by mutableStateOf(false)
        private set
    internal var failed by mutableStateOf(false)
    internal var attempt by mutableStateOf(0)
    private var images by mutableStateOf(emptyMap<String, PickerEmoji>())

    internal fun populate(items: List<PickerEmoji>) {
        images = items.associateBy { it.code }
        custom = items
        loaded = true
    }

    operator fun get(code: String) = images[code]?.custom()
}

@Composable
fun rememberEmojiCatalog(reader: ReaderContext): EmojiCatalog {
    val model = hiltViewModel<EmojiModel>()
    val catalog = remember(reader) { EmojiCatalog() }
    LaunchedEffect(reader, catalog.attempt) {
        catalog.failed = false
        try {
            catalog.populate(model.source.emoji(reader))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            catalog.failed = true
        }
    }
    return catalog
}

@Composable
fun EmojiPicker(reader: ReaderContext, enabled: Boolean, select: (String) -> Unit) {
    var open by remember(reader) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = enabled) { Text(stringResource(R.string.inline_emoji)) }
    if (open) EmojiDialog(reader, { open = false }, select)
}

@Composable
internal fun EmojiDialog(reader: ReaderContext, close: () -> Unit, select: (String) -> Unit) {
    EmojiDialog(rememberEmojiCatalog(reader), close, select)
}

/** Chooses one emoji: of the system's in their categories, or of the server's own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmojiDialog(catalog: EmojiCatalog, close: () -> Unit, select: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf(false) }
    fun choose(code: String) {
        close()
        select(code)
    }
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(SHEET_HEIGHT)) {
            EmojiSearch(query, stringResource(R.string.inline_emoji_search)) { query = it }
            if (query.isNotBlank()) {
                FoundEmoji(catalog, query.trim(), ::choose)
                return@Column
            }
            PrimaryTabRow(if (server) 1 else 0) {
                Tab(!server, { server = false }, text = { Text(stringResource(R.string.inline_emoji_all)) })
                Tab(server, { server = true }, text = { Text(stringResource(R.string.inline_emoji_server)) })
            }
            if (server) ServerEmoji(catalog, ::choose) else SystemEmoji(::choose)
        }
    }
}

@Composable
private fun SystemEmoji(select: (String) -> Unit) {
    LazyRow {
        items(listOf("👍", "❤️", "😂", "🎉", "🙏", "🔥", "🥰", "😭")) { emoji ->
            TextButton(onClick = { select(emoji) }, Modifier.testTag("quick-reaction-$emoji")) {
                Text(emoji, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
    val choose by rememberUpdatedState(select)
    val dark = MaterialTheme.colorScheme.surface.luminance() < DARK
    AndroidView(
        factory = { context ->
            val theme = if (dark) R.style.EmojiPickerDark else R.style.EmojiPickerLight
            EmojiPickerView(ContextThemeWrapper(context, theme)).apply {
                setOnEmojiPickedListener { choose(it.emoji) }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Every emoji of the server by category, found by typing its code, an alias or its category. */
@Composable
fun EmojiDirectory(reader: ReaderContext, modifier: Modifier = Modifier, select: (PickerEmoji) -> Unit) {
    val catalog = rememberEmojiCatalog(reader)
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier) {
        EmojiSearch(query, stringResource(R.string.inline_emoji_directory_search)) { query = it }
        val term = query.trim(':', ' ')
        if (term.isEmpty()) {
            ServerEmoji(catalog) { code -> catalog.custom.firstOrNull { it.code == code }?.let(select) }
            return@Column
        }
        val found = remember(term, catalog.custom) { catalog.custom.matching(term) }
        if (found.isEmpty()) {
            StateMessage(stringResource(R.string.inline_emoji_no_match, term))
        } else {
            LazyVerticalGrid(GridCells.Adaptive(CELL), Modifier.fillMaxSize()) {
                items(found, key = { it.code }) { item -> EmojiCell(item) { select(item) } }
            }
        }
    }
}

@Composable
private fun EmojiSearch(query: String, placeholder: String, change: (String) -> Unit) {
    OutlinedTextField(
        query,
        change,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        singleLine = true,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (query.isEmpty()) {
            null
        } else {
            {
                IconButton(onClick = { change("") }) {
                    Icon(Icons.Filled.Clear, stringResource(R.string.inline_emoji_clear))
                }
            }
        },
    )
}

private fun List<PickerEmoji>.matching(term: String) = filter { item ->
    item.code.contains(term, true) || item.aliases.any { it.contains(term, true) } ||
        item.category?.contains(term, true) == true
}

@Composable
private fun ServerEmoji(catalog: EmojiCatalog, select: (String) -> Unit) {
    if (catalog.custom.isEmpty()) {
        if (!catalog.loaded && !catalog.failed) {
            LoadingState()
            return
        }
        StateMessage(
            stringResource(if (catalog.failed) R.string.inline_emoji_failed else R.string.inline_emoji_none),
            action = if (catalog.failed) stringResource(R.string.social_retry) else null,
            onAction = { catalog.attempt++ },
        )
        return
    }
    val groups = remember(catalog.custom) { catalog.custom.groupBy { it.category.orEmpty() }.toSortedMap() }
    LazyVerticalGrid(GridCells.Adaptive(CELL), Modifier.fillMaxSize()) {
        groups.forEach { (category, emoji) ->
            if (category.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionHeader(category) }
            }
            items(emoji, key = { it.code }) { EmojiCell(it, select) }
        }
    }
}

@Composable
private fun FoundEmoji(catalog: EmojiCatalog, query: String, select: (String) -> Unit) {
    val typed = remember(query) { query.isSingleEmoji() }
    val term = query.trim(':', ' ')
    val custom = remember(term, catalog.custom) { catalog.custom.matching(term) }
    val system = remember(term) { named.filter { it.second.contains(term, true) } }
    if (!typed && custom.isEmpty() && system.isEmpty()) {
        StateMessage(stringResource(R.string.inline_emoji_no_match, term))
        return
    }
    if (typed) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { select(query) }) { Text(stringResource(R.string.inline_emoji_use, query)) }
        }
    }
    LazyVerticalGrid(GridCells.Adaptive(CELL), Modifier.fillMaxSize()) {
        items(custom, key = { it.code }) { EmojiCell(it, select) }
        items(system, key = { it.first }) { (emoji, _) ->
            Cell({ select(emoji) }) { Text(emoji, style = MaterialTheme.typography.titleLarge) }
        }
    }
}

@Composable
private fun EmojiCell(item: PickerEmoji, select: (String) -> Unit) = Cell({ select(item.code) }) {
    MotionImage(item.image, item.code, Modifier.size(28.dp), still = item.staticImage)
}

@Composable
private fun Cell(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(CELL).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private val CELL = 48.dp
private const val SHEET_HEIGHT = 0.8f
private const val DARK = 0.5f

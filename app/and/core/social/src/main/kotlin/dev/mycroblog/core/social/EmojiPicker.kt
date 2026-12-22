package dev.mycroblog.core.social

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.EmojiChoice
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class EmojiModel @Inject constructor(val library: EmojiLibrary) : ViewModel()

/** The own emoji of the server of [reader], which a picker offers and a room draws the reactions of its people with. */
class EmojiCatalog internal constructor(internal val reader: ReaderContext, internal val library: EmojiLibrary) {
    internal var server by mutableStateOf(library.held(reader))
        private set
    internal var failed by mutableStateOf(false)
        private set
    internal var attempt by mutableStateOf(0)

    internal suspend fun load() {
        failed = false
        try {
            server = library.server(reader)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    operator fun get(code: String) = server?.custom?.get(code)
}

/** Reads what every picker shows after the first screen is drawn, so that a picker opens with it. */
@Composable
fun PrepareEmoji(library: EmojiLibrary) {
    val language = pickerLanguage()
    LaunchedEffect(library, language) { library.prepare(language) }
}

@Composable
fun rememberEmojiCatalog(reader: ReaderContext): EmojiCatalog =
    rememberEmojiCatalog(reader, hiltViewModel<EmojiModel>().library)

@Composable
internal fun rememberEmojiCatalog(reader: ReaderContext, library: EmojiLibrary): EmojiCatalog {
    val catalog = remember(reader, library) { EmojiCatalog(reader, library) }
    LaunchedEffect(catalog, catalog.attempt) { catalog.load() }
    return catalog
}

@Composable
internal fun EmojiDialog(reader: ReaderContext, close: () -> Unit, select: (String) -> Unit) {
    EmojiDialog(rememberEmojiCatalog(reader), close, select)
}

/** Chooses one emoji, of Unicode or of the server, and closes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmojiDialog(catalog: EmojiCatalog, close: () -> Unit, select: (String) -> Unit) {
    // Half a low window would show no emoji under the search.
    val low = LocalWindowInfo.current.containerDpSize.height < LOW
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden,
        if (low) {
            setOf(SheetValue.Hidden, SheetValue.Expanded)
        } else {
            setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
        },
    )
    val scope = rememberCoroutineScope()
    val chosen by rememberUpdatedState { choice: EmojiChoice, code: String ->
        catalog.library.used(catalog.reader, choice.code)
        close()
        select(code)
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet) {
        EmojiBoard(
            catalog,
            BottomSheetDefaults.ContainerColor,
            Modifier.fillMaxWidth().fillMaxHeight().imePadding(),
            // The keyboard would cover the results in half the height.
            onSearch = { scope.launch { sheet.expand() } },
        ) { choice, code -> chosen(choice, code) }
    }
}

/** Every emoji of the server by category, found by typing its code, an alias or its category. */
@Composable
fun EmojiDirectory(reader: ReaderContext, modifier: Modifier = Modifier, select: (PickerEmoji) -> Unit) {
    val catalog = rememberEmojiCatalog(reader)
    ServerBoard(catalog, modifier) { choice, _ -> catalog.server?.sources?.get(choice.code)?.let(select) }
}

private val LOW = 600.dp

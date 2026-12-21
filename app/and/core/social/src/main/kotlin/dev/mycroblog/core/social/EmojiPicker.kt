package dev.mycroblog.core.social

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

@HiltViewModel
internal class EmojiModel @Inject constructor(val source: ComposerSource) : ViewModel()

private val groups = listOf(
    0x1F600..0x1F64F,
    0x1F440..0x1F450,
    0x1F400..0x1F43F,
    0x1F32D..0x1F37F,
    0x1F380..0x1F3CA,
    0x1F680..0x1F6A5,
    0x1F490..0x1F4FF,
    0x1F900..0x1F9FF,
)
private fun String.withTone(tone: String): String = if (isNotEmpty() &&
    UCharacter.hasBinaryProperty(codePointAt(0), UProperty.EMOJI_MODIFIER_BASE)
) {
    this + tone
} else {
    this
}

private fun String.isSingleEmoji(): Boolean {
    if (isBlank() || length > 130 || !UCharacter.hasBinaryProperty(codePointAt(0), UProperty.EMOJI)) return false
    if (length == 1 && first().code < 128) return false
    return BreakIterator.getCharacterInstance().apply { setText(this@isSingleEmoji) }.next() == length
}

private val tones = listOf("", "🏻", "🏼", "🏽", "🏾", "🏿")
private val unicode = groups.flatMapIndexed { index, range ->
    range.filter(Character::isDefined).map { code ->
        PickerEmoji(
            String(Character.toChars(code)),
            "",
            groups[index].first.toString(),
            listOf(Character.getName(code).orEmpty()),
        )
    }
}

/** The room can resolve reactions without opening the picker or fetching the list per participant. */
class EmojiCatalog internal constructor() {
    internal var custom by mutableStateOf(emptyList<PickerEmoji>())
        private set
    internal var failed by mutableStateOf(false)
    internal var attempt by mutableStateOf(0)
    private var images by mutableStateOf(emptyMap<String, PickerEmoji>())

    internal fun populate(items: List<PickerEmoji>) {
        images = items.associateBy { it.code }
        custom = items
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

@Composable
fun EmojiDialog(catalog: EmojiCatalog, close: () -> Unit, select: (String) -> Unit) {
    val custom = catalog.custom
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf<String?>(null) }
    var tone by remember { mutableStateOf("") }
    val single = remember(query) { query.isSingleEmoji() }
    val matches = remember(query, group, custom) {
        val term = query.trim(':', ' ')
        (custom + unicode).filter { item ->
            (group == null || item.category == group) &&
                (
                    item.code.contains(term, true) || item.aliases.any { it.contains(term, true) } ||
                        item.category?.contains(term, true) == true
                    )
        }
    }
    AlertDialog(
        onDismissRequest = close,
        text = {
            Column {
                OutlinedTextField(query, {
                    query = it
                    group = null
                }, Modifier.fillMaxWidth(), singleLine = true, label = {
                    Text(stringResource(R.string.inline_emoji_search))
                })
                if (query.isBlank() && group == null) {
                    androidx.compose.foundation.lazy.LazyRow {
                        items(listOf("👍", "❤️", "😂", "🎉", "🙏", "🔥", "🥰", "😭")) { emoji ->
                            val glyph = emoji.withTone(tone)
                            TextButton(modifier = Modifier.testTag("quick-reaction-$emoji"), onClick = {
                                close()
                                select(glyph)
                            }) { Text(glyph, style = MaterialTheme.typography.titleLarge) }
                        }
                    }
                }
                if (single) {
                    TextButton(onClick = {
                        close()
                        select(query)
                    }) { Text(stringResource(R.string.inline_emoji_use, query)) }
                }
                if (catalog.failed) {
                    TextButton(onClick = { catalog.attempt++ }) { Text(stringResource(R.string.inline_emoji_failed)) }
                }
                androidx.compose.foundation.lazy.LazyRow {
                    items(groups.size) { index ->
                        val code = groups[index].first
                        FilterChip(group == code.toString(), {
                            group = if (group == code.toString()) null else code.toString()
                        }, label = { Text(String(Character.toChars(code))) })
                    }
                    val categories = custom.mapNotNull { it.category }.distinct()
                    items(categories.size) { index ->
                        val category = categories[index]
                        FilterChip(group == category, {
                            group = if (group ==
                                category
                            ) {
                                null
                            } else {
                                category
                            }
                        }, label = { Text(category) })
                    }
                }
                androidx.compose.foundation.lazy.LazyRow {
                    items(tones.size) { index ->
                        FilterChip(tone == tones[index], { tone = tones[index] }, label = { Text("👍" + tones[index]) })
                    }
                }
                LazyVerticalGrid(columns = GridCells.Adaptive(52.dp), modifier = Modifier.heightIn(max = 300.dp)) {
                    items(matches) { item ->
                        val value = item.code.withTone(tone)
                        TextButton(onClick = {
                            close()
                            select(value)
                        }) {
                            if (item.image.isEmpty()) {
                                Text(value, style = MaterialTheme.typography.titleLarge)
                            } else {
                                MotionImage(item.image, value, Modifier.size(26.dp), still = item.staticImage)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

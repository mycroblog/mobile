package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.RadioRow
import java.util.Locale

/** The languages written in more than one way, which their code alone does not tell apart. */
private val variants = listOf("en-GB", "en-US", "es-419", "pt-BR", "pt-PT", "zh-Hans", "zh-Hant")

/** The name of the language [tag] in the language of [reader], such as "Japanese", or the tag when it has no name. */
internal fun languageName(tag: String, reader: Locale): String {
    val name = Locale.forLanguageTag(tag).getDisplayName(reader)
    return if (name.isBlank()) tag else name.replaceFirstChar { it.titlecase(reader) }
}

/**
 * The language tags to choose from: [first] in their order, then every other one by its name. A [query] matches the
 * name in the reader's language, the language's own name, and the tag.
 */
internal fun languageChoices(query: String, first: List<String>, reader: Locale): List<String> {
    val preferred = first.filter { it.isNotBlank() }.distinct()
    val others = (Locale.getISOLanguages().filter { it.length == 2 } + variants - preferred.toSet())
        .filter { languageName(it, reader) != it }
        .sortedWith(compareBy(java.text.Collator.getInstance(reader)) { languageName(it, reader) })
    val term = query.trim()
    if (term.isEmpty()) return preferred + others
    return (preferred + others).filter { tag ->
        languageName(tag, reader).contains(term, ignoreCase = true) ||
            languageName(tag, Locale.forLanguageTag(tag)).contains(term, ignoreCase = true) ||
            tag.equals(term, ignoreCase = true)
    }
}

/** The languages this person is most likely to choose: those of the device. */
@Composable
internal fun deviceLanguages(): List<String> {
    val locales = LocalConfiguration.current.locales
    return remember(locales) { List(locales.size()) { locales[it].language } }
}

@Composable
internal fun languageName(tag: String): String = languageName(tag, LocalConfiguration.current.locales[0])

/** Chooses a language by its name. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LanguageSheet(selected: String, first: List<String>, choose: (String) -> Unit, close: () -> Unit) {
    val reader = LocalConfiguration.current.locales[0]
    var query by rememberSaveable { mutableStateOf("") }
    val tags = remember(query, first, reader) { languageChoices(query, first, reader) }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        OutlinedTextField(
            query,
            { query = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            label = { Text(stringResource(R.string.language_search)) },
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 320.dp)) {
            items(tags, key = { it }) { tag ->
                RadioRow(languageName(tag, reader), tag == selected, Modifier.padding(horizontal = 16.dp)) {
                    choose(tag)
                    close()
                }
            }
            if (tags.isEmpty()) {
                item { Text(stringResource(R.string.language_none), Modifier.padding(16.dp)) }
            }
        }
    }
}

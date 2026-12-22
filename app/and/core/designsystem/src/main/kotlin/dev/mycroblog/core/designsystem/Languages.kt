package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.chosenLanguage
import dev.mycroblog.core.model.postLanguage
import java.text.Collator
import java.util.Locale

/** The code of a text in several languages. */
private const val SEVERAL = "mul"

/** The languages written in more than one way, which their code alone does not tell apart. */
private val variants = listOf("en-GB", "en-US", "es-419", "pt-BR", "pt-PT", "zh-Hans", "zh-Hant")

/** The name of the language [tag] in the language of [reader], such as "Japanese", or null when it names none. */
fun languageName(tag: String, reader: Locale): String? {
    val locale = Locale.forLanguageTag(tag.chosenLanguage() ?: return null)
    val language = locale.getDisplayLanguage(reader)
    // A code without a name is given back as it is.
    if (language.isBlank() || language == locale.language || locale.language == SEVERAL) return null
    return locale.getDisplayName(reader).replaceFirstChar { it.titlecase(reader) }
}

/**
 * The language tags to choose from: [first] in their order, then every other one by its name. A [query] matches the
 * name in the reader's language, the language's own name, and the tag.
 */
fun languageChoices(query: String, first: List<String>, reader: Locale): List<String> {
    val preferred = first.mapNotNull { it.chosenLanguage() }.distinct()
    val others = (Locale.getISOLanguages().filter { it.length == 2 } + variants - preferred.toSet())
        .filter { languageName(it, reader) != null }
        .sortedWith(compareBy(Collator.getInstance(reader)) { languageName(it, reader) })
    val term = query.trim()
    if (term.isEmpty()) return preferred + others
    return (preferred + others).filter { tag ->
        languageName(tag, reader).orEmpty().contains(term, ignoreCase = true) ||
            languageName(tag, Locale.forLanguageTag(tag)).orEmpty().contains(term, ignoreCase = true) ||
            tag.equals(term, ignoreCase = true)
    }
}

/** The languages this person is most likely to choose: those of the device. */
@Composable
fun deviceLanguages(): List<String> {
    val locales = LocalConfiguration.current.locales
    return remember(locales) { List(locales.size()) { locales[it].postLanguage }.distinct() }
}

/** The name of the language [tag] in the language of the app, or words that say it is not known. */
@Composable
fun languageName(tag: String): String =
    languageName(tag, LocalConfiguration.current.locales[0]) ?: stringResource(R.string.language_unknown)

/** Chooses a language by its name. */
@Composable
fun LanguageSheet(selected: String, first: List<String>, choose: (String) -> Unit, close: () -> Unit) {
    LanguageSearch(first, close) { tag ->
        RadioRow(languageName(tag), tag == selected, Modifier.padding(horizontal = 16.dp)) {
            choose(tag)
            close()
        }
    }
}

/** Finds languages by their names, with those of [first] on top. */
@Composable
fun LanguageSearch(
    first: List<String>,
    close: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    row: @Composable (String) -> Unit,
) {
    val reader = LocalConfiguration.current.locales[0]
    SearchSheet(
        label = stringResource(R.string.language_search),
        none = stringResource(R.string.language_none),
        find = remember(first, reader) { { query -> languageChoices(query, first, reader) } },
        onClose = close,
        header = header,
        row = row,
    )
}

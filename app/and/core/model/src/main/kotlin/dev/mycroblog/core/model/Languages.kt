package dev.mycroblog.core.model

import java.util.Locale

/** How the server writes that a post has no language, or that the account chose none for its posts. */
const val NO_LANGUAGE = "und"

/** This language tag, or null when it says that none was chosen. */
fun String?.chosenLanguage(): String? = this?.trim()?.takeUnless { it.isEmpty() || it.equals(NO_LANGUAGE, true) }

/** The language as posts name it: without a region, but with the script for Chinese, which its readers choose by. */
val Locale.postLanguage: String
    get() {
        // The language of a Locale may be an old code (iw, in), which its tag never is.
        val code = toLanguageTag().substringBefore('-')
        return when {
            code != "zh" -> code.chosenLanguage() ?: Locale.ENGLISH.language
            script.isNotEmpty() -> "zh-$script"
            country in listOf("TW", "HK", "MO") -> "zh-Hant"
            else -> "zh-Hans"
        }
    }

/** The language of a new post: the one [chosen] for it, else the account's default, else that of the [device]. */
fun PostingDefaults.newPostLanguage(device: Locale, chosen: String? = null): String =
    chosen.chosenLanguage() ?: language.chosenLanguage() ?: device.postLanguage

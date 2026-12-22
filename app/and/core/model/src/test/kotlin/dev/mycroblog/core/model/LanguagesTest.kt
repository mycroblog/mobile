package dev.mycroblog.core.model

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguagesTest {
    @Test
    fun aNewPostTakesWhatWasChosenThenTheDefaultThenTheDevice() {
        for (none in listOf("", " ", "und", "UND")) {
            val defaults = PostingDefaults(language = none)
            assertEquals("ja", defaults.newPostLanguage(Locale.JAPAN))
            assertEquals("ja", defaults.newPostLanguage(Locale.JAPAN, none))
            assertEquals("fr", defaults.newPostLanguage(Locale.JAPAN, "fr"))
            assertEquals("en", PostingDefaults(language = "en").newPostLanguage(Locale.JAPAN, none))
            assertNull(none.chosenLanguage())
        }
        assertNull(null.chosenLanguage())
    }

    @Test
    fun theDeviceNamesItsLanguageAsPostsDo() {
        val tags = mapOf(
            "ja-JP" to "ja",
            "en-US" to "en",
            "sr-Latn-RS" to "sr",
            "zh-CN" to "zh-Hans",
            "zh" to "zh-Hans",
            "zh-TW" to "zh-Hant",
            "zh-HK" to "zh-Hant",
            "zh-Hans-HK" to "zh-Hans",
            "zh-Hant-TW" to "zh-Hant",
            "iw-IL" to "he",
            "he-IL" to "he",
            "in-ID" to "id",
            "und-JP" to "en",
        )
        assertEquals(tags, tags.mapValues { Locale.forLanguageTag(it.key).postLanguage })
    }
}

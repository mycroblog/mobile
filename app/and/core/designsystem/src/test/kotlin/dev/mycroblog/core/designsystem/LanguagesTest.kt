package dev.mycroblog.core.designsystem

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LanguagesTest {
    @get:Rule val compose = createComposeRule()

    private val nameless = listOf("und", "UND", "mul", "", " ", "qqq", "qqq-JP", "not a tag")

    private fun names(tags: List<String>): List<String> {
        var names = emptyList<String>()
        compose.setContent { names = tags.map { languageName(it) } }
        compose.waitForIdle()
        return names
    }

    @Test
    fun aLanguageWithoutANameIsNeverShownAsItsTag() {
        nameless.forEach { assertNull(it, languageName(it, Locale.ENGLISH)) }
        assertEquals("Japanese", languageName("ja", Locale.ENGLISH))
        assertEquals(List(nameless.size) { "Unknown language" } + "Japanese", names(nameless + "ja"))
    }

    @Test
    @Config(qualifiers = "ja")
    fun theWordsForAnUnknownLanguageAreInTheLanguageOfTheApp() {
        assertEquals(listOf("不明な言語", "英語"), names(listOf("und", "en")))
    }

    @Test
    fun noLanguageIsNoChoice() {
        assertEquals("ja", languageChoices("", listOf("und", "", "ja"), Locale.ENGLISH).first())
        assertFalse("und" in languageChoices("und", emptyList(), Locale.ENGLISH))
    }

    @Test
    @Config(qualifiers = "zh-rTW")
    fun theLanguageOfTheDeviceKeepsTheScriptOfChinese() {
        var tags = emptyList<String>()
        compose.setContent { tags = deviceLanguages() }
        compose.waitForIdle()
        assertEquals("zh-Hant", tags.first())
    }
}

package dev.mycroblog.feature.timeline.impl

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import dev.mycroblog.core.model.PostTranslation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TranslationTest {
    @get:Rule val compose = createComposeRule()

    private fun words(source: String): String {
        var words = ""
        compose.setContent { words = translationLanguages(PostTranslation(source, "ja", null)) }
        compose.waitForIdle()
        return words
    }

    @Test
    fun aTranslationNamesBothLanguages() = assertEquals("English to Japanese", words("en"))

    @Test
    fun aTranslationFromNoLanguageNamesOnlyTheOther() = assertEquals("Translated to Japanese", words("und"))

    @Test
    @Config(qualifiers = "ja")
    fun theSameInJapanese() = assertEquals("日本語への翻訳", words("und"))
}

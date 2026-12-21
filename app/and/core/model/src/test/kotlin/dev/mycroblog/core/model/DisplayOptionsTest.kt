package dev.mycroblog.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayOptionsTest {
    @Test
    fun filterKeepsUndeterminedAndSelectedLanguages() {
        val options = DisplayOptions(languages = listOf("ja"))
        assertTrue(options.accepts(null))
        assertTrue(options.accepts(""))
        assertTrue(options.accepts("und"))
        assertTrue(options.accepts("JA"))
        assertFalse(options.accepts("en"))
    }

    @Test
    fun validateShortcodeOnlyForNewEmoji() {
        assertFalse(EmojiSubmission("a").valid)
        assertFalse(EmojiSubmission("a-3").valid)
        assertTrue(EmojiSubmission("A_3").valid)
        assertTrue(EmojiSubmission("", replacing = "id").valid)
    }
}

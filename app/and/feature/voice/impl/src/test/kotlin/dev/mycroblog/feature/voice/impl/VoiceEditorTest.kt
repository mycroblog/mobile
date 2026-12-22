package dev.mycroblog.feature.voice.impl

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceEditorTest {
    @Test
    fun namesTheIconAsThePickerWritesIt() {
        assertEquals(":cat_2:", iconCode("cat_2"))
        listOf("", "🎧", "❤️", "👍🏽").forEach { assertEquals(it, iconCode(it)) }
    }
}

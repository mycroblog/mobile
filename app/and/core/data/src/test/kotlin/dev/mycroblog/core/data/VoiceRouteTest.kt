package dev.mycroblog.core.data

import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.AudioOutput.Kind
import dev.mycroblog.core.model.VoiceProcessing
import dev.mycroblog.core.model.VoiceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceRouteTest {
    private val speaker = AudioOutput(1, Kind.SPEAKER, "Phone")
    private val earpiece = AudioOutput(2, Kind.EARPIECE, "Phone")
    private val headset = AudioOutput(3, Kind.BLUETOOTH, "Headset")

    @Test
    fun aCallPlaysOnWhatThePersonWearsAndOtherwiseOnTheSpeaker() {
        assertEquals(headset, preferredOutput(listOf(earpiece, speaker, headset), null))
        assertEquals(speaker, preferredOutput(listOf(earpiece, speaker), null))
        assertNull(preferredOutput(emptyList(), null))
    }

    @Test
    fun aChoiceHoldsWhileItsDeviceIsThere() {
        assertEquals(earpiece, preferredOutput(listOf(earpiece, speaker, headset), earpiece))
        assertEquals(speaker, preferredOutput(listOf(earpiece, speaker), headset))
    }

    @Test
    fun aCallThatPlaysAloudAlwaysReducesTheEcho() {
        val raw = VoiceProcessing(automaticVolume = false, reduction = false)
        assertEquals(raw, raw.applied(headset))
        listOf(speaker, earpiece, null).forEach { assertEquals(raw.copy(reduction = true), raw.applied(it)) }
    }

    @Test
    fun anEditOfARoomSendsOnlyWhatThePersonChanged() {
        val original = VoiceSettings("Radio", tags = listOf("music"), capacity = 5)
        val update = original.copy(description = "Tonight").changes(original)
        assertEquals("Tonight", update.description)
        assertNull(update.name)
        assertNull(update.hashtags)
        assertNull(update.visibility)
        assertNull(update.maxParticipants)
    }
}

package dev.mycroblog.core.data

import dev.mycroblog.core.model.RoomEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceEventTest {
    @Test
    fun microphoneAndSessionEndAreIndependentOfTimelineEvents() {
        val mic = StreamEvent("mic", Fixtures.read("voice/mic.json"))
        assertEquals(RoomEvent.Microphone("aurora", true), voiceEvent(mic))
        assertEquals(RoomEvent.Muted, voiceEvent(StreamEvent("muted", "{}")))
        for (reason in listOf("removed", "ended", "replaced")) {
            assertEquals(RoomEvent.Closed, voiceEvent(StreamEvent(reason, "{}")))
        }
        assertNull(voiceEvent(StreamEvent("future-event", "{}")))
    }
}

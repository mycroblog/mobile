package dev.mycroblog.core.data

import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomExit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceEventTest {
    private val parser = StreamParser()

    private fun receive(event: String, json: String = "{}"): RoomEvent? {
        parser.line("event: $event")
        json.trimEnd().lineSequence().forEach { parser.line("data: $it") }
        return voiceEvent(checkNotNull(parser.line("")))
    }

    @Test
    fun initialStateAndSignalingReachTheCall() {
        parser.line(": connected")
        parser.line("")
        val room = (receive("state", Fixtures.read("voice/state.json")) as RoomEvent.State).room
        assertEquals("room-session", room.people.single().session)
        assertEquals(room.host.id, room.people.single().id)
        assertEquals(true, room.people.single().speaker)
        val signal = """{"kind":"restart","from":"other-session"}"""
        assertEquals(RoomEvent.Signal(signal), receive("signal", signal))
    }

    @Test
    fun customReactionsKeepBothColons() {
        assertEquals(
            RoomEvent.Reaction("aurora", ":wave_cat:"),
            receive("reaction", """{"participant":"aurora","emoji":":wave_cat:"}"""),
        )
    }

    @Test
    fun microphoneAndSessionEndAreIndependentOfTimelineEvents() {
        assertEquals(RoomEvent.Microphone("aurora", true), receive("mic", Fixtures.read("voice/mic.json")))
        assertEquals(RoomEvent.Muted, receive("muted"))
        assertEquals(RoomEvent.Closed(RoomExit.REMOVED), receive("removed", """{"reason":"blocked"}"""))
        assertEquals(RoomEvent.Closed(RoomExit.LOST), receive("removed", """{"reason":"disconnected"}"""))
        assertEquals(RoomEvent.Closed(RoomExit.ENDED), receive("ended", """{"reason":"host"}"""))
        assertEquals(RoomEvent.Closed(RoomExit.REPLACED), receive("replaced"))
        assertNull(receive("future-event"))
    }
}

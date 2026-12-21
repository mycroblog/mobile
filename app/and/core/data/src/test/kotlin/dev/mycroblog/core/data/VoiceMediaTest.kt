package dev.mycroblog.core.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMediaTest {
    @Serializable
    private class Fixture(
        val grant: JsonObject,
        val sessions: Map<String, String>,
        val blocked: List<String>,
        val speakers: List<String>,
        val candidate: MediaSignal,
        val offer: MediaSignal,
    ) {
        fun roster(session: String) = VoiceRoster(session, sessions, blocked, speakers)
    }

    private val data = voiceJson.decodeFromString<Fixture>(
        File(System.getProperty("mycroblog.fixtures"), "voice/media.json").readText(),
    )

    @Test
    fun onlyOneSideOffersAndListenersNeverConnectToEachOther() {
        val listener = data.roster("a")
        val speaker = data.roster("b")
        assertEquals(setOf("b"), listener.remotes.keys)
        assertEquals(setOf("a", "d"), speaker.remotes.keys)
        assertFalse(listener.speaker)
        assertTrue(speaker.speaker)
        assertFalse(listener.offersTo("b"))
        assertTrue(speaker.offersTo("a"))
        assertFalse(speaker.offersTo("d"))
        assertTrue(data.roster("d").offersTo("b"))
        assertTrue(data.roster("unknown").remotes.isEmpty())
    }

    @Test
    fun onlyLiveUnblockedSpeakersAreAudible() {
        val listener = data.roster("a")
        assertEquals(listOf("1"), data.offer.tracks!!.filter { listener.audible(it.participant) }.map { it.mid })
        assertFalse(listener.hears("d"))
        assertFalse(listener.audible(null))
    }

    @Test
    fun iceIsNestedJsonAndKeepsCandidateOrder() {
        val candidates = data.candidate.ice()
        assertEquals(listOf("candidate:one", "candidate:two"), candidates.map { it.candidate })
        val message = MediaSignal(v = 1, type = "candidate", candidate = voiceJson.encodeToString(candidates.first()))
        val json = voiceJson.decodeFromString<JsonObject>(voiceJson.encodeToString(message))
        assertEquals(setOf("v", "type", "candidate"), json.keys)
        assertTrue(json.getValue("candidate").jsonPrimitive.isString)
        assertEquals(0, message.ice().single().sdpMLineIndex)
    }

    @Test
    fun grantRequiresSecureSocketAndPreservesSingleUseTicket() {
        val raw = data.grant.toString()
        val grant = voiceJson.decodeFromString<MediaGrant>(raw)
        assertTrue(grant.relayOnly)
        assertEquals("turns:relay.example", grant.iceServers.single().urls.single())
        assertEquals("sample+ticket&x=2", grant.socketUrl().queryParameter("ticket"))
        assertEquals("audio", grant.socketUrl().queryParameter("channel"))
        assertThrows(IllegalArgumentException::class.java) {
            voiceJson.decodeFromString<MediaGrant>(raw.replace("wss:", "ws:")).socketUrl()
        }
    }
}

package dev.mycroblog.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFixtureTest {
    private val cases = Json.parseToJsonElement(Fixtures.read("streaming/cases.json")).jsonObject

    @Test
    fun streamFramesRespectTheEventBoundary() {
        val parser = StreamParser()
        for (input in cases.getValue("events").jsonArray) {
            val case = input.jsonObject
            val wire = case.getValue("wire").jsonPrimitive.content
            val event = wire.lineSequence().mapNotNull(parser::line).single()
            assertEquals(case.getValue("kind").jsonPrimitive.content, event.kind)
            case["id"]?.let {
                assertEquals(it, Json.parseToJsonElement(event.data).jsonObject["id"])
            }
        }
    }

    @Test
    fun heartbeatDeadlineAndServerDelays() {
        for (input in cases.getValue("heartbeat").jsonArray) {
            val case = input.jsonObject
            val elapsed = case.getValue("elapsedSeconds").jsonPrimitive.long
            assertEquals(case.getValue("expired").jsonPrimitive.boolean, streamHeartbeatExpired(elapsed * 1_000))
        }
        for (input in cases.getValue("retry").jsonArray) {
            val case = input.jsonObject
            val delay = streamRetryMillis(
                case.getValue("status").jsonPrimitive.int,
                case.getValue("retryAfter").jsonPrimitive.content,
                attempt = 0,
                nowMillis = 0L,
            )
            assertTrue(delay >= case.getValue("minimumSeconds").jsonPrimitive.long * 1_000)
        }
    }
}

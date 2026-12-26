package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both apps remove, and count as unread, what shared/fixtures/web-push/read.json says. */
class ReadElsewhereTest {
    private val fixture = ApiJson.parseToJsonElement(Fixtures.read("web-push/read.json")).jsonObject
    private val shown = fixture.getValue("shown").jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun aMessageCoversWhatWasReadAndNoOtherTypeDoes() {
        for (case in fixture.getValue("cases").jsonArray.map { it.jsonObject }) {
            val message = runCatching { WebPush.decodeRead("${case["message"]}".encodeToByteArray()) }
            val read = case.getValue("read")
            val unread = case.getValue("unread").jsonPrimitive.int
            if (read is JsonNull) {
                assertTrue(message.isFailure)
                assertEquals(unread, WebPush.decode("${case["message"]}".encodeToByteArray()).unread)
            } else {
                val covered = shown.filter(message.getOrThrow()::covers)
                assertEquals(read.jsonArray.map { it.jsonPrimitive.content }, covered)
                assertEquals(unread, message.getOrThrow().unread)
            }
        }
    }
}

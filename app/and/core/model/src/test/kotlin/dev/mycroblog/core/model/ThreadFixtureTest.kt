package dev.mycroblog.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [arrangeThread] orders the post of shared/fixtures/thread/status.json and its context.json as thread/expected.json
 * says, as both apps must: the ancestors oldest first at depth 0, the post at depth 0, then the descendants in the
 * server's order, each one deeper by one than the post it replies to, and at depth 1 when that one is not in the thread.
 */
class ThreadFixtureTest {
    private fun read(path: String): JsonObject = Json.parseToJsonElement(Fixtures.read(path)).jsonObject

    private fun JsonObject.id(): String = getValue("id").jsonPrimitive.content

    private fun JsonObject.inReplyToId(): String? =
        get("in_reply_to_id")?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private val status = read("thread/status.json")
    private val context = read("thread/context.json")

    private fun statuses(key: String): List<JsonObject> = context.getValue(key).jsonArray.map { it.jsonObject }

    private val expected = read("thread/expected.json").getValue("items").jsonArray.map { element ->
        val item = element.jsonObject
        ThreadEntry(
            id = item.id(),
            role = ThreadRole.valueOf(item.getValue("role").jsonPrimitive.content.uppercase()),
            depth = item.getValue("depth").jsonPrimitive.int,
        )
    }

    @Test
    fun theThreadIsInTheOrderOfTheFixture() {
        val arranged = arrangeThread(
            ancestors = statuses("ancestors").map { it.id() },
            focus = status.id(),
            descendants = statuses("descendants").map { ThreadReply(it.id(), it.inReplyToId()) },
        )
        assertEquals("the thread differs from thread/expected.json", expected, arranged)
    }

    @Test
    fun aPostWithNoContextIsItsThreadAlone() {
        assertEquals(
            listOf(ThreadEntry(status.id(), ThreadRole.FOCUS, 0)),
            arrangeThread(ancestors = emptyList(), focus = status.id(), descendants = emptyList()),
        )
    }
}

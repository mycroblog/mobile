package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusContext
import dev.mycroblog.core.model.ThreadEntry
import dev.mycroblog.core.model.ThreadRole
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [threadOrder] orders the answers of my, shared/fixtures/thread/status.json and context.json, as thread/expected.json
 * says, as both apps must.
 */
class ThreadFixtureTest {
    private val status = ApiJson.decodeFromString(Status.serializer(), Fixtures.read("thread/status.json"))
    private val context = ApiJson.decodeFromString(StatusContext.serializer(), Fixtures.read("thread/context.json"))
    private val expected = ApiJson.parseToJsonElement(Fixtures.read("thread/expected.json")).jsonObject
        .getValue("items").jsonArray.map { element ->
            val item = element.jsonObject
            ThreadEntry(
                id = item.getValue("id").jsonPrimitive.content,
                role = ThreadRole.valueOf(item.getValue("role").jsonPrimitive.content.uppercase()),
                depth = item.getValue("depth").jsonPrimitive.int,
            )
        }

    @Test
    fun theAnswersOfMyAreInTheOrderOfTheFixture() {
        assertEquals("the thread differs from thread/expected.json", expected, threadOrder(status, context))
    }
}

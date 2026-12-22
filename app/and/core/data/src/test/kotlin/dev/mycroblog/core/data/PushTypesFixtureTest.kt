package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Both apps ask for the types of shared/fixtures/web-push/alerts.json, no more than the 32 that the server takes. */
class PushTypesFixtureTest {
    private val types = ApiJson.parseToJsonElement(Fixtures.read("web-push/alerts.json")).jsonObject
        .getValue("topics").jsonArray.flatMap { it.jsonObject.getValue("types").jsonArray }
        .map { it.jsonPrimitive.content }

    @Test
    fun aSubscriptionAsksForTheTypesOfTheFixture() {
        assertEquals(types.sorted(), alerts.map { it.value }.sorted())
        assertEquals(32, alerts.size)
    }
}

package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Both apps ask for the types of shared/fixtures/web-push/alerts.json, and an older server for 32 of them. */
class PushTypesFixtureTest {
    private val fixture = ApiJson.parseToJsonElement(Fixtures.read("web-push/alerts.json")).jsonObject
    private val types = fixture.getValue("topics").jsonArray.flatMap { it.jsonObject.getValue("types").jsonArray }
        .map { it.jsonPrimitive.content }

    @Test
    fun aSubscriptionAsksForTheTypesOfTheFixture() {
        assertEquals(types.sorted(), alerts.map { it.value }.sorted())
        val later = fixture.getValue("later").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(later, laterAlerts.map { it.value })
        assertEquals(32, (alerts - laterAlerts).size)
    }
}

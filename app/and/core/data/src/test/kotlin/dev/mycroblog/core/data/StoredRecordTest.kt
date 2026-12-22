package dev.mycroblog.core.data

import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.ServerDraft
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoredRecordTest {
    private val json = storeJson()
    private val draft = ServerDraft("id", PostDraft(text = "Hello"), null, 1, null)

    @Test
    fun aDraftStoredBeforeItsFailureWasKeptIsRead() {
        val old = JsonObject(json.encodeToJsonElement(draft).jsonObject - "failure")
        assertEquals(draft, json.stored<ServerDraft>(old.toString()))
    }

    @Test
    fun aRecordOfAnotherShapeIsAsIfNotThere() {
        assertNull(json.stored<ServerDraft>("""{"id":"id"}"""))
        assertNull(json.stored<ServerDraft>("not JSON"))
        assertNull(json.stored<ServerDraft>(null))
    }
}

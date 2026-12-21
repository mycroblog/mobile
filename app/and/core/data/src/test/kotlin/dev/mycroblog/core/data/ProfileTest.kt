package dev.mycroblog.core.data

import dev.mycroblog.core.api.installApi
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileFieldInput
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileTest {
    @Test
    fun uploadIncludesPurposeAndWaitsForProcessing() = runBlocking {
        val id = UUID.randomUUID()
        var uploads = 0
        var polls = 0
        val engine = MockEngine { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            fun media(state: String) = """{"id":"$id","type":"image","state":"$state","meta":{"focus":{"x":0,"y":0}}}"""
            if (request.url.encodedPath == "/api/v1/media") {
                uploads++
                val body = request.body.toByteArray().decodeToString()
                assertTrue(body.contains("name=purpose") || body.contains("name=\"purpose\""))
                assertTrue(body.contains("\r\n\r\navatar\r\n"))
                assertTrue(body.contains("image/jpeg"))
                assertTrue(checkNotNull(request.headers["Idempotency-Key"]).isNotBlank())
                respond(media("processing"), HttpStatusCode.Accepted, headers)
            } else {
                polls++
                assertEquals("/api/v1/media/$id", request.url.encodedPath)
                respond(media("ready"), headers = headers)
            }
        }
        HttpClient(engine) { installApi("https://example.org") }.use { client ->
            assertEquals(id, client.uploadAccountImage(byteArrayOf(1, 2, 3), "image/jpeg", "avatar"))
            assertEquals(1, uploads)
            assertEquals(1, polls)
        }
    }

    @Test
    fun partialChangeKeepsInheritedSettingsAndImages() {
        val original = ProfileDraft()
        val draft = original.copy(indexable = true)
        val request = draft.request(original, null, null)
        assertEquals(true, request.indexable)
        assertNull(request.feedEnabled)
        assertNull(request.avatarMediaId)
        assertNull(request.fields)
        assertEquals(false, draft.copy(feed = false).request(original, null, null).feedEnabled)
    }

    @Test
    fun replacementsAndLimits() {
        val original = ProfileDraft(domains = "example.org", fields = listOf(ProfileFieldInput("Site", "example.org")))
        val draft = ProfileDraft()
        val request = draft.request(original, "", null)
        assertEquals("", request.avatarMediaId)
        assertTrue(checkNotNull(request.fields).isEmpty())
        assertTrue(checkNotNull(request.attributionDomains).isEmpty())
        assertEquals(
            listOf("example.org", "other.example"),
            draft.copy(domains = " example.org \n\n other.example ").websites,
        )
        assertTrue(draft.copy(name = "🌈".repeat(30)).valid)
        assertFalse(draft.copy(name = "🌈".repeat(31)).valid)
        assertFalse(draft.copy(fields = List(5) { ProfileFieldInput() }).valid)
    }
}

package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.StatusesClient
import dev.mycroblog.core.api.installApi
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostAudience
import dev.mycroblog.core.model.PostDetail
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRule
import dev.mycroblog.core.model.PostTranslation
import dev.mycroblog.core.model.SocialAction
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PostDetailTest {
    private val id = "01890a5d-ac96-774b-bcce-b30209970003"

    @Test
    fun policyChangesOnlyOneRuleAndNeverNarrowsTheManualAudience() {
        val action = SocialAction(
            ActionKind.POLICY,
            id,
            "announce",
            rule = PostRule(PostAudience.MENTIONED, PostAudience.FOLLOWERS),
        )
        val change = action.policyChange()
        assertNull(change.reply)
        assertNull(change.quote)
        assertEquals(InteractionAudience.MENTIONED, change.announce?.automatic)
        assertEquals(InteractionAudience.FOLLOWERS, change.announce?.manual)
        assertThrows(IllegalArgumentException::class.java) {
            action.copy(rule = PostRule(PostAudience.EVERYONE, PostAudience.FOLLOWERS)).policyChange()
        }
    }

    @Test
    fun translationIncludesWarningsPollAndAttribution() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("/api/v1/statuses/$id/translation", request.url.encodedPath)
            respond(
                """{"language":"en","source_language":"ja","content":"<p>A &amp; B</p>","spoiler_text":"Warning",
                   "poll_options":["Tea","Coffee"],"media_attachments":[],"provider":{"name":"Example","id":"name"}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        HttpClient(engine) { installApi("https://example.org") }.use { client ->
            val request = PostDetailRequest(id, PostDetail.TRANSLATION, "en")
            val page = StatusesClient(client).details(request, RetryAfterRecorder())
            val item = page.entries.single()
            assertEquals(PostTranslation("ja", "en", "Example"), item.translation)
            assertEquals("A & B\nTea\nCoffee", item.body)
            assertEquals("Warning", item.warning)
        }
    }
}

package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.Audience
import dev.mycroblog.core.model.AudienceRule
import dev.mycroblog.core.model.DisplayOptions
import dev.mycroblog.core.model.Interaction
import dev.mycroblog.core.model.MembershipState
import dev.mycroblog.core.model.NoticeChannel
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.PreferenceChange
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What an account manages on its server: typed, with the server's own reason for a refusal. */
class AccountToolRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ReaderContext("https://my.example", "1")
    private val database = inMemoryStore()
    private val vault = MemoryVault()
    private val stored by lazy { ReaderPreferences(folder.newFolder()) }
    private val sent = mutableListOf<String>()
    private val received = CompletableDeferred<Unit>()
    private var answer: CompletableDeferred<Unit>? = null
    private val answered = CompletableDeferred<Unit>()
    private var body = "{}"
    private var status = HttpStatusCode.OK
    private val engine = MockEngine { request ->
        if (request.method != HttpMethod.Get) {
            sent += request.body.toByteArray().decodeToString()
            received.complete(Unit)
            answer?.await()
            answered.complete(Unit)
        }
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val accounts by lazy {
        AccountRepository(
            engine,
            stored.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            database,
            ReaderRepository(engine, stored.store),
            CountingRevocations(),
        )
    }
    private val tools by lazy { AccountToolRepository(engine, accounts) }

    private fun signedIn(test: suspend () -> Unit) = runBlocking {
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        stored.store.edit {
            it[stringPreferencesKey("accounts")] =
                """[{"origin":"https://my.example","id":"1","username":"a","displayName":"A"}]"""
        }
        test()
    }

    @After
    fun close() = runBlocking {
        stored.close()
        database.close()
        engine.close()
    }

    @Test
    fun oneChangeSendsOnlyItselfAndTheDisplayFollowsTheAnswer() = signedIn {
        body = PREFERENCES
        val rule = AudienceRule(Audience.MENTIONED, Audience.EVERYONE)

        val preferences = tools.change(context, PreferenceChange.Rule(Interaction.QUOTE, rule))

        assertEquals(
            """{"default_interaction_policy":{"quote":{"automatic":"mentioned","manual":"everyone"}}}""",
            Json.parseToJsonElement(sent.single()).jsonObject.toString(),
        )
        assertEquals(AudienceRule(Audience.FOLLOWERS, Audience.EVERYONE), preferences.rules[Interaction.REPLY])
        val display = DisplayOptions(null, "Asia/Tokyo", autoInsert = true, smallCards = false, listOf("ja"))
        assertEquals(display, preferences.display)
        assertEquals(display, accounts.displays.first()[context.key])
    }

    @Test
    fun theLanguageOfPostsCanFollowTheDeviceAgain() = signedIn {
        body = PREFERENCES
        assertEquals("ja", tools.change(context, PreferenceChange.PostLanguage("ja")).postLanguage)
        body = PREFERENCES.replace("\"default_post_language\":\"ja\"", "\"default_post_language\":\"und\"")

        assertNull(tools.change(context, PreferenceChange.PostLanguage(null)).postLanguage)

        assertEquals(listOf("ja", "und").map { """{"default_post_language":"$it"}""" }, sent)
    }

    @Test
    fun aRefusalSaysWhatTheServerSaid() = signedIn {
        status = HttpStatusCode.UnprocessableEntity
        body = """{"type":"about:blank","title":"Invalid request","status":422,"detail":"Not a time zone."}"""

        val failure = runCatching { tools.change(context, PreferenceChange.Zone("Mars/Base")) }.exceptionOrNull()

        failure as AccountToolFailure
        assertEquals(TimelineFailure.Problem("Not a time zone."), failure.failure)
        assertEquals(false, failure.unavailable)
        status = HttpStatusCode.Forbidden
        val hidden = runCatching { tools.badges(context) }.exceptionOrNull() as AccountToolFailure
        assertTrue(hidden.unavailable)
    }

    @Test
    fun aWriteEndsEvenWhenItsScreenIsLeft() = signedIn {
        body = """{"listed":true}"""
        val gate = CompletableDeferred<Unit>()
        answer = gate
        val screen = CoroutineScope(Dispatchers.Default).launch { tools.setListed(context, true) }
        withTimeout(5_000) { received.await() }

        screen.cancelAndJoin()
        gate.complete(Unit)

        withTimeout(5_000) { answered.await() }
        assertEquals("""{"listed":true}""", sent.single())
    }

    @Test
    fun valuesOfANewerServerAreNeverShownRaw() = signedIn {
        body = """{"rows":[
            {"group":"mention","section":"ordinary","types":[],"in_app":{"enabled":true,"fixed":true}},
            {"group":"telepathy","section":"ordinary","types":[],"in_app":{"enabled":true,"fixed":false}}]}"""
        val row = tools.delivery(context).single()
        assertEquals(NoticeKind.MENTION, row.kind)
        assertEquals(setOf(NoticeChannel.APP), row.channels.keys)
        assertTrue(row.channels.getValue(NoticeChannel.APP).fixed)

        body = """{"subscription":{"id":"$ID","state":"hibernating","plan_id":"$ID","plan_name":"Tea","plan_rank":1,
            "role_id":"$ID","interval":"month","price":{"amount":"500","currency":"JPY"},
            "started_at":"2026-01-01T00:00:00Z"}}"""
        val subscription = checkNotNull(tools.membership(context).subscription)
        assertEquals(MembershipState.UNKNOWN, subscription.state)
        assertEquals("500", subscription.price.amount)
        assertNull(subscription.end)
    }

    private companion object {
        const val ID = "01890a5d-ac96-774b-bcce-b302099a8057"
        const val PREFERENCES =
            """{"locale":"en","locale_follows_browser":true,"time_zone":"Asia/Tokyo","time_zone_chosen":true,
               "time_zone_follows_browser":false,"default_visibility":"public",
               "default_interaction_policy":{"reply":{"automatic":"followers","manual":"everyone"},
               "announce":{"automatic":"everyone"},"quote":{"automatic":"mentioned","manual":"everyone"}},
               "default_post_language":"ja","require_media_description":false,"timeline_auto_insert":true,
               "link_card_size":"large","timeline_languages":["ja"]}"""
    }
}

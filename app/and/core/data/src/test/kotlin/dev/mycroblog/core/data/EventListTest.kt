package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EventListTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = inMemoryStore()
    private val context = ReaderContext("https://example.social", FakeMy.id(99))
    private val upcoming = EventFeed(EventSection.LIST)
    private val past = upcoming.copy(ended = true)
    private lateinit var preferences: ReaderPreferences
    private lateinit var events: EventRepository

    /** Whether the server lists the ended events, as from 0.4.1 on. */
    private var listsEnded = true
    private val engine = MockEngine { request ->
        assertEquals("/api/v1/events", request.url.encodedPath)
        val ended = listsEnded && FakeMy.queryValue(request, "ended") == "true"
        val event = if (ended) event(1, -2) else event(2, 2)
        val body = """{"items":[$event],"next_cursor":"next"}"""
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun event(n: Int, inDays: Int): String {
        val start = Clock.System.now() + inDays.days
        return """
            {"id":"${FakeMy.id(n)}","organizer":${FakeMy.status(1).getValue("account")},"coorganizers":[],
            "title":"Book Club","description":"","visibility":"public","time_zone":"Asia/Tokyo",
            "place_disclosure":"viewers","capacity":0,"board_writers":"readers","attendee_approval":"automatic",
            "places":[],"hidden_places":[],"starts_at":"$start","ends_at":"${start + 1.hours}","state":"scheduled",
            "going_count":1,"created_at":"$start","revised_at":"$start","revision_count":0,
            "viewer":{"organizer":false,"coorganizer":false,"invited":false,"approved":false,
            "board":{"readable":true,"writable":false}}}
        """.trimIndent()
    }

    @Before
    fun open() = runBlocking<Unit> {
        preferences = ReaderPreferences(folder.newFolder())
        val account = SignedInAccount(context.origin, checkNotNull(context.accountId), "reader", "Reader")
        preferences.store.edit { it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(account)) }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val accounts = AccountRepository(
            engine,
            preferences.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            database,
            ReaderRepository(engine, preferences.store),
            CountingRevocations(),
        )
        events = EventRepository(engine, database, accounts)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    @Test
    fun theEndedEventsAreAListOfTheirOwn() = runBlocking {
        for (feed in listOf(past, upcoming)) assertEquals(TimelineLoad.Loaded, events.load(context, feed))
        val ended = events.observe(context, past).first()
        assertEquals(listOf(FakeMy.id(1)), ended.events.map { it.id })
        assertTrue(ended.more)
        assertEquals(listOf(FakeMy.id(2)), events.observe(context, upcoming).first().events.map { it.id })
    }

    @Test
    fun aServerWithoutAListOfEndedEventsShowsNoneAsEnded() = runBlocking {
        listsEnded = false
        assertEquals(TimelineLoad.Loaded, events.load(context, past))
        val page = events.observe(context, past).first()
        assertTrue(page.loaded && page.events.isEmpty())
        assertFalse(page.more)
    }
}

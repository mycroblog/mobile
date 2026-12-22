package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.VoiceFailure
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The voice rooms and the decisions on an account are there without the server, as after a restart. */
class StoredScreensTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = inMemoryStore()
    private val account = SignedInAccount("https://example.social", FakeMy.id(20), "alice", "Alice")
    private val context = account.context
    private lateinit var preferences: ReaderPreferences
    private lateinit var accounts: AccountRepository
    private var offline = false
    private var closed = false
    private var newest = listOf(1, 2)

    private val state = storeJson().parseToJsonElement(Fixtures.read("voice/state.json")).jsonObject
    private val host = state.getValue("host").jsonObject
    private val id = "01890a5d-ac96-774b-bcce-b30209970004"
    private val decision = storeJson().parseToJsonElement(Fixtures.read("moderation/actions.json"))
        .jsonObject.getValue("items").jsonArray.single().jsonObject

    private fun JsonObject.with(vararg changes: Pair<String, JsonElement>) = JsonObject(this + changes)
    private fun room(n: Int) = state.with("id" to JsonPrimitive(FakeMy.id(n)))
    private fun invitation(role: String) = JsonObject(
        mapOf(
            "id" to JsonPrimitive(FakeMy.id(30)),
            "account" to host,
            "role" to JsonPrimitive(role),
            "invited_by_id" to JsonPrimitive(FakeMy.id(20)),
            "invited_at" to JsonPrimitive("2026-12-01T03:04:05Z"),
        ),
    )
    private fun page(items: List<JsonElement>, next: String?) =
        """{"items":[${items.joinToString()}]${next?.let { ""","next_cursor":"$it"""" }.orEmpty()}}"""

    private val engine = MockEngine { request ->
        if (offline) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
        val older = FakeMy.queryValue(request, "cursor") != null
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        val body = when {
            path == "voice/rooms" && older -> page(listOf(room(3)), null)

            path == "voice/rooms" -> page(newest.map(::room), "older")

            path == "voice/rooms/$id" && request.method == HttpMethod.Patch ->
                state.with("description" to JsonPrimitive("Music")).toString()

            path == "voice/rooms/$id" -> {
                if (closed) return@MockEngine respond("", HttpStatusCode.Gone)
                state.toString()
            }

            path.endsWith("/summary") -> """{"id":"$id","state":"ended","name":"Book club","host":$host}"""

            path.endsWith("/invitations") && request.method == HttpMethod.Get ->
                page(listOf(invitation("speaker")), null)

            path.endsWith("/invitations") -> invitation("listener").toString()

            path.contains("/invitations") -> return@MockEngine respond("", HttpStatusCode.NoContent)

            path.endsWith("/appeal") -> decision.with("state" to JsonPrimitive("lifted")).toString()

            path.startsWith("moderation") ->
                page(
                    listOf(if (older) decision.with("id" to JsonPrimitive(FakeMy.id(9))) else decision),
                    "more".takeUnless { older },
                )

            else -> error(path)
        }
        gate?.takeIf { request.method == HttpMethod.Get }?.let {
            gate = null
            reached.complete(Unit)
            it.await()
        }
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }

    /** Holds back the next answer to a request that reads. */
    @Volatile private var gate: CompletableDeferred<Unit>? = null
    private var reached = CompletableDeferred<Unit>()

    /** Runs [body] between the answer to what [load] asks and its writing. */
    private suspend fun during(load: suspend () -> Unit, body: suspend () -> Unit) = coroutineScope {
        val answer = CompletableDeferred<Unit>()
        reached = CompletableDeferred()
        gate = answer
        val loading = launch(Dispatchers.Default) { load() }
        reached.await()
        body()
        answer.complete(Unit)
        loading.join()
    }

    // Each is new, as after a restart.
    private val rooms get() = VoiceRepository(engine, accounts, database)
    private val moderation get() = ModerationRepository(engine, accounts, database)

    @Before
    fun open() = runBlocking<Unit> {
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit { it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(account)) }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val readers = ReaderRepository(engine, preferences.store)
        val oauth = OAuthClient(engine, OAuthConfig.Default)
        accounts = AccountRepository(engine, preferences.store, vault, oauth, database, readers, CountingRevocations())
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    private suspend fun lobby(query: RoomQuery = RoomQuery()) = rooms.list(context, query).first()

    @Test
    fun theLobbyIsThereWithoutTheServer() = runBlocking {
        assertNull(lobby())
        rooms.load(context, RoomQuery())
        rooms.load(context, RoomQuery(), older = true)
        // Accounts are records of their own, and stay as long as a room names them.
        database.timelines().prune(50, 10)
        offline = true
        assertTrue(runCatching { rooms.load(context, RoomQuery()) }.exceptionOrNull() is VoiceFailure)
        val page = checkNotNull(lobby())
        assertEquals(listOf(1, 2, 3).map(FakeMy::id), page.entries.map { it.id })
        assertEquals("@carol", page.entries.first().host?.handle)
        assertNull(page.next)
        assertNull(lobby(RoomQuery(tag = "music")))
        assertNull(lobby(RoomQuery(history = true)))
    }

    @Test
    fun aNewRoomIsPutBeforeThePagesReadBefore() = runBlocking {
        rooms.load(context, RoomQuery())
        rooms.load(context, RoomQuery(), older = true)
        newest = listOf(5, 1)
        rooms.load(context, RoomQuery())
        assertEquals(listOf(5, 1, 2, 3).map(FakeMy::id), lobby()?.entries?.map { it.id })
    }

    @Test
    fun aRoomIsShownAsItWasReadLast() = runBlocking {
        rooms.loadRoom(context, id)
        offline = true
        database.timelines().prune(50, 10)
        val room = checkNotNull(rooms.room(context, id).first()?.room)
        assertEquals("Book club", room.settings.name)
        assertEquals("@carol", room.host.handle)
        assertEquals("room-session", room.people.single().session)
        offline = false
        rooms.edit(context, id, room.settings, room.settings.copy(description = "Music"))
        assertEquals("Music", rooms.room(context, id).first()?.room?.settings?.description)
        closed = true
        rooms.loadRoom(context, id)
        val view = checkNotNull(rooms.room(context, id).first())
        assertNull(view.room)
        assertEquals("Book club", view.summary?.name)
        assertEquals(false, view.summary?.available)
        assertEquals("@carol", view.summary?.host?.handle)
    }

    @Test
    fun invitationsFollowWhatTheReaderChanged() = runBlocking {
        val carol = host.getValue("id").let { (it as JsonPrimitive).content }
        suspend fun guests() = rooms.invitations(context, id).first()?.entries?.map { it.account.id to it.speaker }
        rooms.loadInvitations(context, id)
        assertEquals(listOf(carol to true), guests())
        rooms.act(context, id, RoomAction.INVITE, carol)
        assertEquals(listOf(carol to false), guests())
        rooms.act(context, id, RoomAction.UNINVITE, carol)
        assertEquals(emptyList<Any>(), guests())
    }

    @Test
    fun theDecisionsAreThereWithoutTheServer() = runBlocking {
        assertNull(moderation.history(context).first())
        moderation.loadHistory(context)
        moderation.loadHistory(context, older = true)
        val first = checkNotNull(moderation.history(context).first()).items.first()
        moderation.appeal(context, first.id, "Please look again", "key")
        offline = true
        assertNotNull(runCatching { moderation.loadHistory(context) }.exceptionOrNull())
        val page = checkNotNull(moderation.history(context).first())
        assertEquals(listOf(first.id, FakeMy.id(9)), page.items.map { it.id })
        assertEquals(listOf("lifted", "active"), page.items.map { it.state })
        assertNull(page.cursor)
    }

    @Test
    fun aSlowAnswerLeavesWhatTheReaderChangedMeanwhile() = runBlocking {
        val carol = host.getValue("id").let { (it as JsonPrimitive).content }
        rooms.loadInvitations(context, id)
        during({ rooms.loadInvitations(context, id) }) { rooms.act(context, id, RoomAction.UNINVITE, carol) }
        assertEquals(0, rooms.invitations(context, id).first()?.entries?.size)

        rooms.loadRoom(context, id)
        val settings = checkNotNull(rooms.room(context, id).first()?.room).settings
        during({ rooms.loadRoom(context, id) }) {
            rooms.edit(context, id, settings, settings.copy(description = "Music"))
        }
        assertEquals("Music", rooms.room(context, id).first()?.room?.settings?.description)

        moderation.loadHistory(context)
        val first = checkNotNull(moderation.history(context).first()).items.first()
        during({ moderation.loadHistory(context) }) { moderation.appeal(context, first.id, "Please look again", "key") }
        assertEquals("lifted", moderation.history(context).first()?.items?.single()?.state)
    }

    @Test
    fun aPageThatFollowsNothingAnyMoreIsLeftOut() = runBlocking {
        rooms.load(context, RoomQuery())
        moderation.loadHistory(context)
        suspend fun endsHere(feed: String) {
            val head = database.timelines().social(context.key, feed).first()
            database.timelines().setSocial(listOf(head.copy(cursor = "another")))
        }
        during({ rooms.load(context, RoomQuery(), older = true) }) { endsHere("VOICE_ROOMS:") }
        during({ moderation.loadHistory(context, older = true) }) { endsHere("MODERATION") }
        assertEquals(listOf(1, 2).map(FakeMy::id), lobby()?.entries?.map { it.id })
        assertEquals("another", lobby()?.next)
        assertEquals(1, moderation.history(context).first()?.items?.size)
    }
}

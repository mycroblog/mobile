package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.SignedInAccount
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PushRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val alice = SignedInAccount("https://example.social", "alice", "alice", "Alice")
    private val bob = alice.copy(id = "bob", username = "bob", displayName = "Bob")
    private val cache = inMemoryStore()
    private val calls = mutableListOf<String>()
    private val removed = mutableListOf<String>()
    private var registrations = 0
    private var offline = false
    private var enabled = true
    private var state = PushState()

    /** The types that the server says it sends, or null while it has no subscription. */
    private var subscribed: List<String>? = null
    private var most = 128

    /** Whether the server tells of reads elsewhere, or null for a server that does not know of them. */
    private var reads: Boolean? = null
    private val scheduler = object : PushScheduler {
        override fun synchronize() = Unit
        override fun cancel(registrationId: String) {
            removed += registrationId
        }
    }
    private val store = PushStore(scheduler, { state }, { state = Json.decodeFromString(Json.encodeToString(it)) })
    private lateinit var preferences: ReaderPreferences
    private lateinit var accounts: AccountRepository
    private lateinit var push: PushRepository
    private val engine = MockEngine { request ->
        val path = request.url.encodedPath
        val auth = request.headers[HttpHeaders.Authorization]
        val call = "${request.method.value} $path"
        calls += call
        val body = request.body.toByteArray().decodeToString()
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        when {
            call == "GET /api/v1/instance" -> {
                val fixture = Fixtures.read("instance/response.json")
                val instance = if (enabled) fixture.replaceFirst("{", """{"push_server_key":"server",""") else fixture
                respond(instance, headers = json)
            }

            call == "POST /push/registrations" -> {
                assertEquals("mobile.mycroblog.dev", request.url.host)
                assertNull(auth)
                assertTrue(body.contains("server"))
                assertFalse(body.contains("alice"))
                val id = "reg${++registrations}"
                val endpoint = "https://mobile.mycroblog.dev/push/send/$id"
                respond("""{"id":"$id","secret":"secret-$id","endpoint":"$endpoint"}""", HttpStatusCode.Created, json)
            }

            path.startsWith("/push/registrations/") -> {
                assertEquals("mobile.mycroblog.dev", request.url.host)
                assertEquals("Bearer secret-${path.substringAfterLast('/')}", auth)
                if (call.startsWith("PATCH")) assertEquals("""{"token":"rotated"}""", body)
                respond("", if (offline) HttpStatusCode.ServiceUnavailable else HttpStatusCode.NoContent)
            }

            call == "PUT /api/v1/push/subscription" -> {
                assertEquals("example.social", request.url.host)
                val endpoint = Json.parseToJsonElement(body).jsonObject.getValue("endpoint").jsonPrimitive.content
                val key = if (auth == "Bearer alice") alice.context.key else bob.context.key
                assertEquals(state.subscriptions.getValue(key).relay.endpoint, endpoint)
                assertFalse(body.contains("privateKey"))
                assertFalse(body.contains("device-token"))
                assertTrue(body.contains("mention"))
                val types = Json.parseToJsonElement(body).jsonObject.getValue("alerts").jsonArray
                if (types.size > most) return@MockEngine respond("", HttpStatusCode.UnprocessableEntity)
                assertTrue(body.contains(""""notifications_read":true"""))
                respond(
                    """{"id":"${FakeMy.id(1)}","endpoint":"$endpoint","alerts":[],"server_key":"server"}""",
                    headers = json,
                )
            }

            call == "GET /api/v1/push/subscription" -> {
                val key = if (auth == "Bearer alice") alice.context.key else bob.context.key
                val endpoint = state.subscriptions.getValue(key).relay.endpoint
                subscribed?.let {
                    val types = Json.encodeToString(it)
                    respond(
                        """{"id":"${FakeMy.id(1)}","endpoint":"$endpoint","alerts":$types${
                            reads?.let { read -> ""","notifications_read":$read""" }.orEmpty()
                        },"server_key":"server"}""",
                        headers = json,
                    )
                } ?: respond("", HttpStatusCode.NotFound)
            }

            call == "DELETE /api/v1/push/subscription" || call == "POST /oauth/revoke" ->
                respond("", HttpStatusCode.NoContent)

            else -> error(call)
        }
    }

    @Before
    fun open() = runBlocking<Unit> {
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit { it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(alice, bob)) }
        val vault = MemoryVault()
        for (account in listOf(alice, bob)) {
            vault.write(account.context.key, Tokens(account.id, "refresh", Long.MAX_VALUE))
        }
        accounts = AccountRepository(
            engine,
            preferences.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            cache,
            ReaderRepository(engine, preferences.store),
            CountingRevocations(),
            push = store,
        )
        push = PushRepository(engine, accounts, store)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        engine.close()
        cache.close()
    }

    @Test
    fun separateKeysAndEndpointsTokenRotationOnlyContactsRelay() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        val first = state.subscriptions.getValue(alice.context.key)
        val second = state.subscriptions.getValue(bob.context.key)
        assertNotEquals(first.relay.endpoint, second.relay.endpoint)
        assertFalse(first.keys.privateKey.contentEquals(second.keys.privateKey))
        calls.clear()
        assertTrue(push.synchronize("rotated"))
        assertEquals(listOf("PATCH /push/registrations/reg1", "PATCH /push/registrations/reg2"), calls)
        assertEquals(first.relay, state.subscriptions.getValue(alice.context.key).relay)
    }

    @Test
    fun emptyOrCorruptMessageResolvesOnlyByRegistrationAndSignOutForgetsIt() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        val data = mapOf("registration" to "reg2")
        assertEquals(ReceivedPush(bob, null, null), push.receive(data))
        assertEquals(
            ReceivedPush(bob, null, null),
            push.receive(data + mapOf("body" to "bad", "encoding" to "aes128gcm")),
        )
        assertNull(push.receive(mapOf("registration" to "unknown")))
        assertNull(push.receive(data + ("quiet" to "true")))
        accounts.signOut(bob)
        assertNull(push.receive(data))
        assertEquals(listOf("reg2"), removed)
        assertEquals(setOf(alice.context.key), state.subscriptions.keys)
        assertEquals("reg2", state.pendingDeletes.single().id)
    }

    @Test
    fun disableRemovesBothSubscriptionsAndRetriesFailedRelayDeletes() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        offline = true
        assertFalse(push.synchronize(null))
        assertEquals(2, calls.count { it == "DELETE /api/v1/push/subscription" })
        assertEquals(2, state.pendingDeletes.size)
        assertTrue(state.subscriptions.isEmpty())
        offline = false
        assertTrue(push.synchronize(null))
        assertTrue(state.pendingDeletes.isEmpty())
        assertTrue(push.synchronize("device-token"))
        assertEquals(4, registrations)
    }

    @Test
    fun missingServerSubscriptionIsRepairedWithoutNewKeysOrRegistration() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        val keys = state.subscriptions.getValue(alice.context.key).keys
        assertTrue(push.synchronize("device-token"))
        assertEquals(2, registrations)
        assertEquals(4, calls.count { it == "PUT /api/v1/push/subscription" })
        assertTrue(keys.privateKey.contentEquals(state.subscriptions.getValue(alice.context.key).keys.privateKey))
    }

    @Test
    fun aSubscriptionToOtherTypesIsReplacedAndOneToTheSameIsLeft() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        subscribed = listOf("mention", "favourite", "boost", "follow")
        calls.clear()
        assertTrue(push.synchronize("device-token"))
        assertEquals(2, calls.count { it == "PUT /api/v1/push/subscription" })
        subscribed = alerts.map { it.value }.reversed()
        calls.clear()
        assertTrue(push.synchronize("device-token"))
        assertEquals(List(2) { "GET /api/v1/push/subscription" }, calls)
        assertEquals(2, registrations)
    }

    @Test
    fun aSubscriptionThatIsNotToldOfReadsElsewhereIsReplacedWhereTheServerCan() = runBlocking {
        assertTrue(push.synchronize("device-token"))
        subscribed = alerts.map { it.value }
        for ((offered, puts) in listOf(false to 2, true to 0, null to 0)) {
            reads = offered
            calls.clear()
            assertTrue(push.synchronize("device-token"))
            assertEquals(puts, calls.count { it == "PUT /api/v1/push/subscription" })
        }
        assertEquals("reg1", push.registration(alice.context))
    }

    @Test
    fun aServerThatTakesFewerTypesIsAskedForThoseItTakes() = runBlocking {
        most = 32
        assertTrue(push.synchronize("device-token"))
        assertEquals(2, registrations)
        assertEquals(4, calls.count { it == "PUT /api/v1/push/subscription" })
    }

    @Test
    fun theTypesFitTheServersLimitAndIncludeEventsAndVoiceChatButNoModeration() {
        val types = alerts.map { it.value }
        assertEquals(types.distinct(), types)
        assertTrue(types.size <= 128)
        assertTrue(types.none { it.startsWith("admin_") })
        assertTrue(types.containsAll(listOf("event_reminder", "event_invited", "voice_room_invited", "reaction")))
    }

    @Test
    fun unsupportedInstanceNeverSharesDeviceToken() = runBlocking {
        enabled = false
        assertTrue(push.synchronize("device-token"))
        assertEquals(0, registrations)
    }
}

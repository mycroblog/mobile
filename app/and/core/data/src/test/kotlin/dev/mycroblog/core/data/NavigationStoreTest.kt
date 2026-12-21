package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.model.NavigationOrder
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.navigation
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NavigationStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun overridesStayLocalToTheAccountAndResetToTheLatestServerOrder() = runBlocking<Unit> {
        val folder = temp.newFolder()
        val database = inMemoryStore()
        val my = FakeMy()
        var preferences = ReaderPreferences(folder)
        val first = SignedInAccount("https://example.social", "one", "first", "First")
        val second = first.copy(id = "two", username = "second")
        val custom = Json.decodeFromString<NavigationOrder>(Fixtures.read("navigation/order.json"))
        fun launch() = AccountRepository(
            my.engine,
            preferences.store,
            MemoryVault(),
            OAuthClient(my.engine, OAuthConfig.Default),
            database,
            ReaderRepository(my.engine, preferences.store),
            CountingRevocations(),
        )
        try {
            preferences.store.edit {
                it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(first, second))
            }
            val accounts = launch()
            accounts.saveNavigation(first.context, custom)
            accounts.refreshInstances()
            val default = checkNotNull(accounts.shown.first().navigation).order
            assertEquals("home", default.bar.first())
            preferences.close()
            preferences = ReaderPreferences(folder)
            val restored = launch()
            assertEquals(custom, restored.accounts.first().first().navigationOrder)
            restored.show(second)
            assertNull((restored.shown.first() as ShownContext.SignedIn).account.navigationOrder)
            restored.saveNavigation(first.context, null)
            restored.show(first)
            val reset = (restored.shown.first() as ShownContext.SignedIn).account
            assertNull(reset.navigationOrder)
            assertEquals(default, reset.navigation?.order)
            restored.saveNavigation(first.context, custom)
            restored.signOut(first)
            restored.saveNavigation(first.context, custom)
            assertEquals(second.context, restored.accounts.first().single().context)
            assertNull(restored.accounts.first().single().navigationOrder)
        } finally {
            preferences.close()
            database.close()
            my.engine.close()
        }
    }

    @Test
    fun theAnonymousReaderCachesServerNavigationAndOnlyPublishedFundingFields() = runBlocking<Unit> {
        val folder = temp.newFolder()
        val response = Json.parseToJsonElement(Fixtures.read("instance/response.json")).jsonObject
        val order = Json.parseToJsonElement(Fixtures.read("navigation/order.json"))
        var visibility = "percent"
        val engine = MockEngine {
            val meter = Json.parseToJsonElement(
                """{"label":"2026-11","starts_on":"2026-11-01","ends_on":"2026-11-30","visibility":"$visibility",
                   "percent":120,"covered":true,"estimated":false,"rail":true,
                   "income":{"amount":"1200","currency":"JPY"},"target":{"amount":"1000","currency":"JPY"}}""",
            )
            val instance = JsonObject(
                response + mapOf(
                    "navigation" to order,
                    "supporter_list_visibility" to JsonPrimitive("signed_in"),
                    "funding_meter" to meter,
                ),
            )
            respond(instance.toString(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        var preferences = ReaderPreferences(folder)
        try {
            ReaderRepository(engine, preferences.store).choose(checkNotNull(ServerAddress.parse("example.social")))
            preferences.close()
            preferences = ReaderPreferences(folder)
            val reader = ReaderRepository(engine, preferences.store)
            val server = checkNotNull(reader.reader.first()?.navigation)
            assertEquals("events", server.order.bar.first())
            assertFalse(server.supporters)
            assertTrue(server.funding?.covered == true)
            assertNull(server.funding?.income)
            assertNull(server.funding?.target)
            visibility = "amounts"
            assertTrue(reader.refreshInstance())
            assertEquals("1200 JPY", reader.reader.first()?.navigation?.funding?.income)
            reader.forget("https://example.social")
            assertNull(reader.reader.first())
        } finally {
            preferences.close()
            engine.close()
        }
    }
}

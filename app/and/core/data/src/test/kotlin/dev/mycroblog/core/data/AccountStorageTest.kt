package dev.mycroblog.core.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.TokenVault
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.DisplayOptions
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignInStatus
import dev.mycroblog.core.model.VoiceProcessing
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What this device keeps of the accounts, and what becomes of it when a part of it fails (ADR-0007 §3, §4, §6). */
class AccountStorageTest {
    @get:Rule val folder = TemporaryFolder()

    private val my = "https://my.example"
    private val silent = "https://silent.example"
    private val accountsKey = stringPreferencesKey("accounts")
    private val database = inMemoryStore()
    private val vault = FailingVault()
    private val preferences by lazy { ReaderPreferences(folder.newFolder()) }
    private val signInFolder by lazy { folder.newFolder() }
    private val signInPreferences by lazy { ReaderPreferences(signInFolder) }
    private var accountAnswers = true
    private val revoked = mutableListOf<String>()
    private val engine = MockEngine { request ->
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        if (request.url.host == "silent.example") awaitCancellation()
        when (request.url.encodedPath) {
            "/oauth/token" -> respond(
                """{"access_token":"access","refresh_token":"refresh","expires_in":3600}""",
                headers = json,
            )

            "/oauth/revoke" -> {
                revoked += URLDecoder.decode(request.body.toByteArray().decodeToString(), "UTF-8")
                    .substringAfter("token=").substringBefore('&')
                respond("", HttpStatusCode.OK)
            }

            "/api/v1/accounts/verify_credentials" ->
                if (accountAnswers) respond(ALICE, headers = json) else throw IOException("no answer")

            "/api/v1/preferences" -> respond(PREFERENCES, headers = json)

            "/api/v1/instance" -> respond(FakeMy.instanceFixture(), headers = json)

            else -> error(request.url.encodedPath)
        }
    }
    private val oauth = OAuthClient(engine, OAuthConfig.Default)

    private fun repository(store: DataStore<Preferences> = preferences.store) = AccountRepository(
        engine,
        store,
        vault,
        oauth,
        database,
        ReaderRepository(engine, preferences.store),
        CountingRevocations(),
    )

    @After
    fun close() = runBlocking {
        preferences.close()
        signInPreferences.close()
        database.close()
        engine.close()
    }

    private suspend fun stored(json: String) = preferences.store.edit { it[accountsKey] = json }

    @Test
    fun theListOfAnEarlierVersionStillLoads() = runBlocking {
        stored(
            """[{"origin":"$my","id":"1","username":"alice","displayName":"Alice","avatar":"$my/a.png",""" +
                """"timelines":["LOCAL","FEDERATED"]},""" +
                """{"origin":"$my","id":"2","username":"bob","displayName":"Bob","needsSignIn":true}]""",
        )
        val (alice, bob) = repository().accounts.first()
        assertEquals("alice", alice.username)
        assertEquals(2, alice.timelines.size)
        assertTrue(bob.needsSignIn)
        assertFalse(bob.signInAsked)
    }

    @Test
    fun anEntryThatCannotBeReadHidesNoOtherAndIsNeverLost() = runBlocking {
        val broken = """{"origin":"$my","id":"9","username":{"new":"format"}}"""
        stored("""[$broken,{"origin":"$my","id":"2","username":"bob","displayName":"Bob"}]""")
        val accounts = repository()
        assertEquals(listOf("bob"), accounts.accounts.first().map { it.username })

        assertTrue(accounts.addAccount(my, TOKENS) is SignInResult.SignedIn)

        assertEquals(setOf("bob", "alice"), accounts.accounts.first().map { it.username }.toSet())
        assertTrue(broken in checkNotNull(preferences.store.data.first()[accountsKey]))
    }

    @Test
    fun theTermsAreAskedUntilTheReaderAgrees() = runBlocking {
        val terms = TermsRepository(preferences.store)
        assertFalse(terms.agreed())
        terms.agree()
        assertTrue(TermsRepository(preferences.store).agreed())
    }

    @Test
    fun theProcessingOfTheMicrophoneIsRemembered() = runBlocking {
        val voice = VoicePreferencesRepository(preferences.store)
        assertEquals(VoiceProcessing(), voice.processing.first())
        val chosen = VoiceProcessing(automaticVolume = true, reduction = false)
        voice.choose(chosen)
        assertEquals(chosen, VoicePreferencesRepository(preferences.store).processing.first())
    }

    @Test
    fun theEmojiThatAnAccountChoseLeaveWithItAndTheToneStays() = runBlocking {
        val accounts = repository()
        accounts.addAccount(my, TOKENS)
        val alice = accounts.accounts.first().single()
        val habits = EmojiHabitsRepository(accounts, preferences.store)
        habits.chooseTone(3)
        listOf("🎉", ":blob:", ":blob:").forEach { habits.used(alice.context, it) }
        assertEquals(listOf(":blob:", "🎉"), habits.frequent(alice.context))

        accounts.signOut(alice)
        habits.used(alice.context, "🎉")

        assertEquals(emptyList<String>(), habits.frequent(alice.context))
        assertEquals(3, habits.tone.first())
    }

    @Test
    fun aListThatCannotBeReadIsSetAsideBeforeANewOneIsSaved() = runBlocking<Unit> {
        stored("not a list")
        val accounts = repository()
        assertTrue(accounts.accounts.first().isEmpty())

        accounts.addAccount(my, TOKENS)

        assertEquals("alice", accounts.accounts.first().single().username)
        assertEquals(
            setOf("not a list"),
            preferences.store.data.first()[stringSetPreferencesKey("accounts_unreadable")],
        )
    }

    @Test
    fun aCorruptFileIsKeptBesideTheNewOne() = runBlocking {
        val file = File(folder.newFolder(), "accounts.preferences_pb").apply { writeText("corrupt") }
        setAsideWhenCorrupt(file).handleCorruption(CorruptionException("corrupt"))
        val copy = checkNotNull(file.parentFile?.listFiles()).single { it != file }
        assertEquals("corrupt", copy.readText())
    }

    @Test
    fun anAccountWhoseTokensCannotBeReadMustSignInAgain() = runBlocking {
        stored("""[{"origin":"$my","id":"$ALICE_ID","username":"alice","displayName":"Alice"}]""")
        val accounts = repository()
        val session = checkNotNull(accounts.session(accounts.accounts.first().single().context))

        assertNull(session.validAccessToken())

        assertTrue(accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun anExpiryIsToldOnceUntilTheReaderOpensTheAccountAgain() = runBlocking {
        stored("""[{"origin":"$my","id":"$ALICE_ID","username":"alice","displayName":"Alice"}]""")
        val accounts = repository()
        suspend fun alice() = accounts.accounts.first().single()
        val session = checkNotNull(accounts.session(alice().context))
        session.validAccessToken()
        assertFalse(alice().signInAsked)

        accounts.signInAsked(alice().context)
        session.validAccessToken()
        assertTrue(alice().signInAsked)

        accounts.show(alice())
        assertFalse(alice().signInAsked)
    }

    @Test
    fun aRefreshShowsTheNewNameAndSettingsWithoutWaitingForAnotherServer() = runBlocking {
        stored(
            """[{"origin":"$silent","id":"1","username":"bob","displayName":"Bob"},""" +
                """{"origin":"$my","id":"$ALICE_ID","username":"alice","displayName":"Old name"}]""",
        )
        val accounts = repository()
        accounts.accounts.first().forEach { vault.write(it.context.key, TOKENS) }
        val refresh = async { accounts.refresh() }

        withTimeout(5_000) {
            accounts.accounts.first { list -> list.any { it.displayName == "Alice" && it.avatar != null } }
            accounts.displays.first { it.isNotEmpty() }
        }
        refresh.cancel()

        val alice = accounts.accounts.first().last()
        val options = DisplayOptions("ja", "Asia/Tokyo", autoInsert = false, smallCards = true, listOf("ja"))
        assertEquals(mapOf(alice.context.key to options), repository().displays.first())
        accounts.signOut(alice)
        assertTrue(accounts.displays.first().isEmpty())
    }

    @Test
    fun aSignOutThatCannotBeRecordedKeepsTheAccountAndCanBeRepeated() = runBlocking {
        val accounts = repository()
        val alice = (accounts.addAccount(my, TOKENS) as SignInResult.SignedIn).account
        vault.refuses = true

        val failure = runCatching { accounts.signOut(alice) }.exceptionOrNull()

        assertTrue("$failure", failure is IOException)
        assertEquals(listOf(alice), accounts.accounts.first())
        assertNotNull(vault.read(alice.context.key))
        vault.refuses = false
        accounts.signOut(alice)
        assertTrue(accounts.accounts.first().isEmpty())
        assertEquals(listOf("refresh"), revoked)
    }

    private fun signIn(accounts: AccountRepository) = SignInRepository(oauth, accounts, signInPreferences.store)

    private suspend fun SignInRepository.redirect(): String {
        val state = checkNotNull(start(checkNotNull(ServerAddress.parse("my.example")))).substringAfter("&state=")
        return "$redirectUri?code=code&state=$state&iss=$my"
    }

    @Test
    fun aSecondTapLeavesTheSignInUnderWayAsItIs() = runBlocking {
        val accounts = repository()
        val signIn = signIn(accounts)
        val redirect = signIn.redirect()

        assertNull(signIn.start(checkNotNull(ServerAddress.parse("other.example"))))

        assertTrue(signIn.complete(redirect) is SignInResult.SignedIn)
    }

    @Test
    fun aSignInWhoseAccountCannotBeReadIsHeldAcrossTheProcessAndTriedAgain() = runBlocking {
        accountAnswers = false
        val accounts = repository()
        val failed = signIn(accounts).let { it.complete(it.redirect()) }
        assertEquals(
            SignInResult.Failed(SignInFailure.AccountUnread("my.example", SignInFailure.NoAnswer)),
            failed,
        )
        assertTrue(revoked.isEmpty())

        val relaunched = signIn(accounts)
        relaunched.restore()
        val offered = relaunched.status.value as SignInStatus.Finished
        assertTrue((offered.result as SignInResult.Failed).failure is SignInFailure.AccountUnread)
        accountAnswers = true
        relaunched.retryAccount()

        val done = withTimeout(5_000) {
            relaunched.status.first { (it as? SignInStatus.Finished)?.result is SignInResult.SignedIn }
        }
        assertNotNull(done)
        assertNull(accounts.heldSignIn())
        assertEquals("alice", accounts.accounts.first().single().username)
    }

    @Test
    fun givingUpASignInRevokesItsTokens() = runBlocking {
        accountAnswers = false
        val accounts = repository()
        signIn(accounts).let { it.complete(it.redirect()) }

        accounts.abandonSignIns()

        assertEquals(listOf("refresh"), revoked)
        assertTrue(vault.names().isEmpty())
    }

    @Test
    fun storageThatRefusesTheTokensFailsTheSignInAndLeavesNoGrant() = runBlocking {
        vault.refuses = true
        val accounts = repository()

        val result = signIn(accounts).let { it.complete(it.redirect()) }

        assertEquals(SignInResult.Failed(SignInFailure.NotSaved), result)
        assertTrue(accounts.accounts.first().isEmpty())
        assertEquals(listOf("refresh"), revoked)
    }

    /** A vault whose device storage can refuse to keep more. */
    private class FailingVault(private val kept: MemoryVault = MemoryVault()) : TokenVault by kept {
        var refuses = false

        override suspend fun write(name: String, tokens: Tokens) {
            if (refuses) throw IOException("No space left on device")
            kept.write(name, tokens)
        }
    }

    private companion object {
        val TOKENS = Tokens("access", "refresh", Long.MAX_VALUE)
        const val ALICE_ID = "01890a5d-ac96-774b-bcce-000000000001"

        val ALICE: String = JsonObject(
            FakeMy.status(1).getValue("account").jsonObject + Json.parseToJsonElement(
                """{"id":"$ALICE_ID","username":"alice","display_name":"Alice","discoverable":true,"indexable":true,
                "ai_opt_out":false,"feed_enabled":true,"feed_follows_indexable":true,"follows_visibility":"public",
                "attribution_domains":[],"source":{"note":"","fields":[]},
                "avatar":{"small":{"url":"https://my.example/s"},"medium":{"url":"https://my.example/m"},
                "large":{"url":"https://my.example/l"}},
                "posting":{"visibility_ceiling":"public","visibilities":["public"]},
                "statuses_count":3,"follow_requests_count":0,"permissions":[]}""",
            ).jsonObject,
        ).toString()
        const val PREFERENCES =
            """{"locale":"ja","locale_follows_browser":false,"time_zone":"Asia/Tokyo","time_zone_chosen":true,
               "time_zone_follows_browser":false,"default_visibility":"public",
               "default_interaction_policy":{"reply":{"automatic":"everyone"},"announce":{"automatic":"everyone"},
               "quote":{"automatic":"everyone"}},"default_post_language":"ja","require_media_description":false,
               "timeline_auto_insert":false,"link_card_size":"small","timeline_languages":["ja"]}"""
    }
}

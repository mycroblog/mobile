package dev.mycroblog.core.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Pkce
import dev.mycroblog.core.data.auth.RefreshResult
import dev.mycroblog.core.data.auth.TokenResult
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.MediaType
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import java.io.File
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app's sign-in against the local my (task my:up), with the app's OAuth client (the CIMD client of
 * OAuthConfig.Default) and its account repository over an in-memory vault: the code exchange, the refresh, the
 * revocation that ends a sign-in, and the sign-out that leaves nothing of the account (ADR-0007 §4, §6).
 *
 * The browser's part, my's sign-in and consent screens, is done by [HeadlessMy]; everything after the redirect is the
 * app's.
 */
class SignInIntegrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val config = OAuthConfig.Default
    private var offline = false
    private val engine = HeadlessMy.engine { offline }
    private val oauth = OAuthClient(engine, config)
    private val database = inMemoryStore()
    private val vault = MemoryVault()
    private val revocations = CountingRevocations()
    private lateinit var preferences: ReaderPreferences
    private lateinit var readers: ReaderRepository
    private lateinit var accounts: AccountRepository

    /** A second origin of the local my, which the app takes for a second server. */
    private val otherOrigin: String = LocalMy.url.let {
        when {
            "//localhost" in it -> it.replace("//localhost", "//127.0.0.1")
            "//127.0.0.1" in it -> it.replace("//127.0.0.1", "//localhost")
            else -> error("the local my at $it is neither at localhost nor at 127.0.0.1")
        }
    }

    @Before
    fun open() {
        preferences = ReaderPreferences(folder.newFolder())
        readers = ReaderRepository(engine, preferences.store)
        accounts = AccountRepository(engine, preferences.store, vault, oauth, database, readers, revocations)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    /** Signs [person] in through the app's authorize URL and exchanges the code, as the app does after the redirect. */
    private suspend fun tokensOf(person: HeadlessMy.Person): Tokens {
        val pkce = Pkce.generate()
        val state = UUID.randomUUID().toString()
        val callback = person.approve(oauth.authorizeUrl(LocalMy.url, pkce, state))
        assertEquals("the state my sent back", state, callback.parameters["state"])
        val code = callback.parameters["code"] ?: error("no code in $callback")
        val result = oauth.exchangeCode(LocalMy.url, code, pkce.verifier)
        return (result as? TokenResult.Issued)?.tokens ?: error("the code of ${person.username} exchanged for $result")
    }

    private suspend fun add(person: HeadlessMy.Person, origin: String = LocalMy.url): Pair<SignedInAccount, Tokens> {
        val tokens = tokensOf(person)
        return added(origin, tokens) to tokens
    }

    private suspend fun added(origin: String, tokens: Tokens): SignedInAccount {
        val result = accounts.addAccount(origin, tokens)
        return (result as? SignInResult.SignedIn)?.account ?: error("adding the account at $origin answered $result")
    }

    private suspend fun status(accessToken: String, origin: String = LocalMy.url): Int =
        HeadlessMy.verifyCredentials(accessToken, origin).first

    @Test
    fun anOfflinePostSurvivesReopeningAndReceivesAReplyWithMedia() = runBlocking<Unit> {
        val (account, tokens) = add(HeadlessMy.layla)
        val context = account.context
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val timelines = TimelineSync(engine, database, readers, accounts)
        val home = TimelineRepository(database).posts(context, HomeTimeline)
        fun repository() = PostRepository(engine, accounts, timelines, ThreadSync(engine, database, accounts), storage)
        val created = mutableListOf<String>()
        try {
            val first = repository()
            val text = PostDraft(text = "An offline post", visibility = PostVisibility.UNLISTED, language = "en")
            first.save(context, null, text)
            assertEquals(text, repository().load(context, null))
            offline = true
            val key = first.enqueue(context, null, text)
            assertFalse(first.send(key))
            val reopened = repository()
            assertEquals(key, reopened.observe(context).first().single().id)
            offline = false
            assertTrue(reopened.send(key))
            assertTrue(reopened.send(key))
            assertTrue(reopened.observe(context).first().isEmpty())
            val parent = home.first().single()
            created.add(parent.id)
            val fixtures = File(System.getProperty("mycroblog.fixtures"), "posting")
            val files = listOf("image/png" to "sky.png", "video/mp4" to "pattern.mp4", "audio/mpeg" to "tone.mp3")
            val attachments = files.map { (type, file) ->
                reopened.importMedia(context, type, fixtures.resolve(file).inputStream()).copy(description = file)
            }
            val reply = text.copy(text = "A reply", spoilerText = "Test patterns", media = attachments)
            val second = reopened.enqueue(context, parent.id, reply)
            val finished = withTimeout(120_000) { reopened.send(second) }
            val pending = reopened.observe(context).first()
            assertTrue("Reply delivery failed: ${pending.firstOrNull()?.reason}", finished && pending.isEmpty())
            val child = home.first().first()
            created.add(child.id)
            val thread = ThreadRepository(database).thread(context, parent.id).first()
            assertEquals(listOf(parent.id, child.id), thread.posts.map { it.id })
            assertEquals(listOf(MediaType.IMAGE, MediaType.VIDEO, MediaType.AUDIO), child.media.map { it.type })
            assertEquals(files.map { it.second }, child.media.map { it.description })
            assertTrue(child.contentHidden)
        } finally {
            offline = false
            queue.close()
            for (id in created.asReversed()) HeadlessMy.changePost(tokens.accessToken, id)
        }
    }

    @Test
    fun notificationsFromAnotherAccountArriveWithoutARefresh() = runBlocking<Unit> {
        val (reader, tokens) = add(HeadlessMy.layla)
        val other = tokensOf(HeadlessMy.ren).accessToken
        val context = reader.context
        val sync = TimelineSync(engine, database, readers, accounts)
        val notifications = NotificationRepository(engine, database, accounts, sync)
        val follow = "accounts/${reader.id}/follow"
        HeadlessMy.interact(other, follow, remove = true)
        val stream = launch { notifications.stream(context) }
        val home = launch { sync.stream(context, HomeTimeline) }
        val post = HeadlessMy.changePost(tokens.accessToken, text = "A post for notifications")
        try {
            val state = notifications.state(context)
            val rows = notifications.items(context)
            withTimeout(30_000) { state.first { it.loaded } }
            val before = rows.first().map { it.id }.toSet()
            val mention = HeadlessMy.changePost(other, text = "@${reader.username} See this")
            try {
                HeadlessMy.interact(other, "statuses/$post/favourite")
                HeadlessMy.interact(other, "statuses/$post/boost")
                HeadlessMy.interact(other, follow)
                val expected = setOf("mention", "favourite", "boost", "follow")
                val received = withTimeout(30_000) {
                    rows.first { items ->
                        items.filter { it.id !in before }.map { it.type }.containsAll(expected)
                    }
                }.filter { it.id !in before }
                val mentioned = received.first { it.type == "mention" }
                assertEquals(mention, mentioned.post?.post?.id)
                assertEquals(post, received.first { it.type == "favourite" }.post?.post?.id)
                assertEquals(post, received.first { it.type == "boost" }.post?.post?.id)
                assertEquals("@ren", received.first { it.type == "follow" }.account?.handle)
                assertFalse(mentioned.read)
                val unread = withTimeout(10_000) { state.first { it.unreadCount >= 4 }.unreadCount }
                assertEquals(TimelineLoad.Loaded, notifications.markRead(context, mentioned.id))
                withTimeout(10_000) {
                    rows.first { items -> items.any { it.id == mentioned.id && it.read } }
                    state.first { it.unreadCount == unread - 1 }
                }
            } finally {
                HeadlessMy.changePost(other, mention)
            }
        } finally {
            home.cancelAndJoin()
            stream.cancelAndJoin()
            HeadlessMy.changePost(tokens.accessToken, post)
            HeadlessMy.interact(other, follow, remove = true)
        }
    }

    @Test
    fun homeFollowsChangesFromAnotherClient() = runBlocking<Unit> {
        val (account, tokens) = add(HeadlessMy.layla)
        val sync = TimelineSync(engine, database, readers, accounts)
        val store = TimelineRepository(database)
        val stream = launch { sync.stream(account.context, HomeTimeline) }
        val posts = store.posts(account.context, HomeTimeline)
        val token = tokens.accessToken
        try {
            withTimeout(30_000) { store.state(account.context, HomeTimeline).first { it.loaded } }
            val id = HeadlessMy.changePost(token, text = "First edition")
            try {
                withTimeout(20_000) { posts.first { it.firstOrNull()?.id == id } }
                HeadlessMy.changePost(token, id, "Second edition")
                withTimeout(20_000) { posts.first { items -> items.any { it.id == id && it.edited } } }
            } finally {
                HeadlessMy.changePost(token, id)
            }
            withTimeout(20_000) { posts.first { items -> items.none { it.id == id } } }
        } finally {
            stream.cancelAndJoin()
        }
    }

    @Test
    fun theCodeOfTheAppsAuthorizeUrlExchangesForTokensOfThePerson() = runBlocking {
        val pkce = Pkce.generate()
        val state = UUID.randomUUID().toString()
        val callback = HeadlessMy.layla.approve(oauth.authorizeUrl(LocalMy.url, pkce, state))
        assertTrue(
            "my redirected to $callback, not to the app's redirect URI ${config.redirectUri}",
            callback.toString().startsWith(config.redirectUri),
        )
        assertEquals(state, callback.parameters["state"])
        assertEquals("the issuer my names", LocalMy.url, callback.parameters["iss"])
        val code = callback.parameters["code"]!!

        val before = System.currentTimeMillis()
        val result = oauth.exchangeCode(LocalMy.url, code, pkce.verifier)
        val tokens = (result as? TokenResult.Issued)?.tokens ?: throw AssertionError("the code exchanged for $result")
        assertTrue("no access token", tokens.accessToken.isNotEmpty())
        assertTrue("no refresh token", tokens.refreshToken.isNotEmpty())
        assertTrue("the access token expires in the past", tokens.expiresAtMillis > before)
        val (status, account) = HeadlessMy.verifyCredentials(tokens.accessToken)
        assertEquals(200, status)
        assertEquals("layla", account!!.getValue("username").jsonPrimitive.content)

        assertEquals(
            "a code exchanged a second time",
            TokenResult.InvalidGrant,
            oauth.exchangeCode(LocalMy.url, code, pkce.verifier),
        )
    }

    @Test
    fun aRefreshIssuesNewTokens() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        val result = oauth.refresh(LocalMy.url, tokens.refreshToken)
        val refreshed = (result as? TokenResult.Issued)?.tokens ?: throw AssertionError("the refresh answered $result")
        assertNotEquals("the refresh token did not change", tokens.refreshToken, refreshed.refreshToken)
        assertEquals("the new access token", 200, status(refreshed.accessToken))
    }

    @Test
    fun aRevokedRefreshTokenGetsInvalidGrant() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        assertTrue("my did not answer the revocation", oauth.revoke(LocalMy.url, tokens.refreshToken))
        assertEquals(TokenResult.InvalidGrant, oauth.refresh(LocalMy.url, tokens.refreshToken))
    }

    /** The timelines the local my offers a signed-in account, read from its instance as it is. */
    private suspend fun offeredToTheSignedIn(): List<PublicTimeline> {
        val instance = HttpClient(OkHttp).use { client ->
            Json.parseToJsonElement(client.get("${LocalMy.url}/api/v1/instance").bodyAsText()).jsonObject
        }
        if (instance.getValue("single_user").jsonPrimitive.boolean) return emptyList()
        val timelines = instance.getValue("timelines").jsonObject
        return PublicTimeline.entries.filter {
            timelines[it.apiName]?.jsonPrimitive?.content in setOf("everyone", "signed_in")
        }
    }

    @Test
    fun anAddedAccountIsThePersonKeepsItsTokensInTheVaultAndReplacesTheReaderOfItsServer() = runBlocking {
        readers.choose(ServerAddress.parse(LocalMy.url)!!)
        assertTrue("the reader of the local my is not shown", accounts.shown.first() is ShownContext.Anonymous)
        val (account, tokens) = add(HeadlessMy.layla)

        val (_, credentials) = HeadlessMy.verifyCredentials(tokens.accessToken)
        assertEquals(credentials!!.getValue("id").jsonPrimitive.content, account.id)
        assertEquals("layla", account.username)
        assertEquals(LocalMy.url, account.origin)
        assertFalse(account.needsSignIn)
        assertEquals("the timelines offered to the account", offeredToTheSignedIn(), account.timelines)
        assertEquals(listOf(account), accounts.accounts.first())
        assertEquals(ShownContext.SignedIn(account), accounts.shown.first())
        assertEquals("the vault holds one account", 1, vault.names().size)
        assertTrue(
            "the vault does not hold the tokens",
            vault.tokens().containsAll(listOf(tokens.accessToken, tokens.refreshToken)),
        )
    }

    @Test
    fun aSessionRefreshesOnceForEveryoneWaitingAndKeepsTheNewTokensInTheVault() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        val session = accounts.session(account.context) ?: throw AssertionError("no session of the added account")
        assertEquals(tokens.accessToken, session.accessToken())

        // Two requests found the access token refused at once: one refresh serves both.
        val results = listOf(
            async { session.refresh(tokens.accessToken) },
            async { session.refresh(tokens.accessToken) },
        ).awaitAll()
        val refreshed = results.map {
            (it as? RefreshResult.Refreshed)?.accessToken ?: throw AssertionError("a refresh answered $it")
        }
        assertEquals("the two waiting requests got different tokens", refreshed[0], refreshed[1])
        val accessToken = refreshed[0]
        assertNotEquals(tokens.accessToken, accessToken)
        assertEquals(accessToken, session.accessToken())
        assertTrue("the vault does not hold the new access token", accessToken in vault.tokens())
        assertFalse("the vault still holds the spent refresh token", tokens.refreshToken in vault.tokens())
        assertEquals("the new access token", 200, status(accessToken))

        // The sign-in goes on: the next refresh works.
        assertTrue(session.refresh(accessToken) is RefreshResult.Refreshed)
        assertFalse(accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun anAccountWhoseRefreshTokenWasRevokedNeedsSignIn() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        // The sign-in ends elsewhere, as when the person revokes the app on the server.
        HeadlessMy.revoke(tokens.refreshToken, config.clientId)

        val session = accounts.session(account.context)!!
        assertEquals(RefreshResult.Expired, session.refresh(tokens.accessToken))
        assertTrue("the account does not need sign-in", accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun theSyncOfAnAccountCarriesItsTokenAndRefreshesBeforeItExpires() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        // The access token still works on my, but the app takes it for expired.
        val account = added(LocalMy.url, tokens.copy(expiresAtMillis = System.currentTimeMillis()))
        val sync = TimelineSync(engine, database, readers, accounts)
        val timelines = TimelineRepository(database)
        assertTrue("the local my offers no signed-in timeline", account.timelines.isNotEmpty())
        for (timeline in account.timelines) {
            assertEquals("refreshing $timeline", TimelineLoad.Loaded, sync.refresh(account.context, timeline))
            assertTrue("$timeline has no post", timelines.posts(account.context, timeline).first().isNotEmpty())
        }
        assertFalse("the app used the access token it took for expired", tokens.accessToken in vault.tokens())
    }

    @Test
    fun aSyncRefusedWithA401RefreshesAndTriesOnceMore() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        // my refuses the access token the app holds, though it has not expired; its refresh token still works. (Revoking
        // the access token on my would end the refresh token with it.)
        val name = vault.names().single()
        val refused = "my_at_refused"
        vault.write(name, vault.read(name)!!.copy(accessToken = refused))
        assertEquals("the refused access token", 401, status(refused))

        val sync = TimelineSync(engine, database, readers, accounts)
        val timeline = account.timelines.first()
        assertEquals(TimelineLoad.Loaded, sync.refresh(account.context, timeline))
        assertFalse("the vault still holds the refused access token", refused in vault.tokens())
        assertFalse("the vault still holds the spent refresh token", tokens.refreshToken in vault.tokens())
        assertFalse(accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun signingOutOfOneOfTwoAccountsOnTwoServersLeavesNothingOfIt() = runBlocking {
        val (layla, laylaTokens) = add(HeadlessMy.layla)
        val (ren, renTokens) = add(HeadlessMy.ren, otherOrigin)
        assertEquals(setOf(layla, ren), accounts.accounts.first().toSet())
        assertNotEquals(layla.context, ren.context)

        val sync = TimelineSync(engine, database, readers, accounts)
        val timelines = TimelineRepository(database)
        for (account in listOf(layla, ren)) {
            assertEquals(TimelineLoad.Loaded, sync.refresh(account.context, PublicTimeline.LOCAL))
        }
        val renPost = timelines.posts(ren.context, PublicTimeline.LOCAL).first().first().id
        ThreadSync(engine, database, accounts).refresh(ren.context, renPost)
        accounts.show(ren)
        assertEquals(ShownContext.SignedIn(ren), accounts.shown.first())

        accounts.signOut(ren)

        assertEquals("the accounts after signing out of ren", listOf(layla), accounts.accounts.first())
        assertNotEquals("the signed-out account is still shown", ren.context, accounts.shown.first().context)
        // On my: the tokens are revoked.
        assertEquals("ren's access token after the sign-out", 401, status(renTokens.accessToken, otherOrigin))
        assertEquals(TokenResult.InvalidGrant, oauth.refresh(otherOrigin, renTokens.refreshToken))
        assertTrue("a revocation is left to send", accounts.sendPendingRevocations())
        // On the device: no token, no post, no thread, no preference.
        assertFalse(vault.tokens().any { it == renTokens.accessToken || it == renTokens.refreshToken })
        assertEquals(1, vault.names().size)
        assertEquals(null, accounts.session(ren.context))
        assertTrue(timelines.posts(ren.context, PublicTimeline.LOCAL).first().isEmpty())
        assertTrue(timelines.postStates(ren.context).first().isEmpty())
        assertEquals("the store still names ren's server", emptyList<String>(), database.textsContaining(otherOrigin))
        preferences.close()
        val kept = folder.root.walk().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }
        for (secret in listOf(otherOrigin, renTokens.accessToken, renTokens.refreshToken)) {
            assertFalse("the preferences still hold \"$secret\"", kept.any { secret in it })
        }
        // The other account is as it was.
        assertEquals(200, status(laylaTokens.accessToken))
        assertTrue(timelines.posts(layla.context, PublicTimeline.LOCAL).first().isNotEmpty())
        preferences = ReaderPreferences(folder.newFolder())
    }

    @Test
    fun aSignOutWithNoAnswerRevokesOnceMyAnswers() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        offline = true
        accounts.signOut(account)

        assertEquals("the accounts after the sign-out", emptyList<SignedInAccount>(), accounts.accounts.first())
        assertTrue("the revocation was not scheduled", revocations.scheduled > 0)
        assertFalse("a revocation with no answer was taken for sent", accounts.sendPendingRevocations())

        offline = false
        assertEquals("the access token before the revocation is sent", 200, status(tokens.accessToken))
        assertTrue("the pending revocation was not sent", accounts.sendPendingRevocations())
        assertEquals("the access token after the revocation", 401, status(tokens.accessToken))
        assertEquals("the vault after the revocation", emptyList<String>(), vault.tokens())
    }
}

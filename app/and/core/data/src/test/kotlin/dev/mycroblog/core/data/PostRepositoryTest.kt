package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.DraftFocus
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PostRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val account = SignedInAccount("https://example.social", "user", "alice", "Alice")
    private val context = account.context
    private val other = account.copy(id = "other")
    private val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
    private val cache = inMemoryStore()
    private val scheduled = mutableListOf<Pair<String, String>>()
    private val cancelled = mutableListOf<String>()
    private val requests = mutableListOf<Pair<String?, String>>()
    private var now = 1L
    private var status = HttpStatusCode.ServiceUnavailable
    private val engine = MockEngine { request ->
        requests += request.headers["Idempotency-Key"] to request.body.toByteArray().decodeToString()
        if (request.url.encodedPath == "/api/v1/statuses/${FakeMy.id(1)}/reaction") {
            val summary = when (request.method) {
                HttpMethod.Put -> {
                    assertTrue(requests.last().second.contains("👍"))
                    """[{"name":"👍","count":4,"me":true}]"""
                }

                HttpMethod.Delete -> """[{"name":"👍","count":3,"me":false}]"""

                else -> error("Unexpected reaction request")
            }
            val reaction = "reactions" to storeJson().parseToJsonElement(summary)
            val result = JsonObject(FakeMy.status(1) + reaction)
            return@MockEngine respond(
                result.toString(),
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        if (request.url.encodedPath.endsWith("/media/${FakeMy.id(99)}")) {
            return@MockEngine respond(
                """{"id":"${FakeMy.id(99)}","type":"image","state":"ready","meta":{"focus":{"x":0.0,"y":0.0}}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val response = if (status == HttpStatusCode.Created) {
            FakeMy().answered(1).toString()
        } else if (status.value == 422) {
            """{"type":"/api/v1/problems/status-rejected","status":422,"title":"Held","hook_decision_id":"ref"}"""
        } else {
            """{"type":"about:blank","title":"No permission","status":${status.value}}"""
        }
        respond(response, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private lateinit var preferences: ReaderPreferences
    private lateinit var storage: OutboxStorage
    private lateinit var accounts: AccountRepository
    private lateinit var posts: PostRepository

    @Before
    fun open() = runBlocking<Unit> {
        val scheduler = object : PostScheduler {
            override suspend fun schedule(context: String, id: String) {
                scheduled += context to id
            }

            override suspend fun cancel(context: String) {
                cancelled += context
            }
        }
        storage = OutboxStorage(queue, folder.newFolder(), scheduler) { uri ->
            val mime = if (uri.endsWith("unsupported")) "application/pdf" else "image/png"
            mime to "copied on receipt".byteInputStream()
        }
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit {
            it[stringPreferencesKey("accounts")] =
                storeJson().encodeToString(listOf(account, other))
        }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val readers = ReaderRepository(engine, preferences.store)
        accounts = AccountRepository(
            engine,
            preferences.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            cache,
            readers,
            CountingRevocations(),
            storage,
        )
        accounts.deviceLocale = { Locale.JAPAN }
        posts = PostRepository(
            engine,
            accounts,
            TimelineSync(engine, cache, readers, accounts),
            ThreadSync(engine, cache, accounts),
            storage,
        ) { now }
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        queue.close()
        cache.close()
        engine.close()
    }

    private fun actions() = SocialActionRepository(engine, accounts, cache, storage, { _, _, _ -> }) { now }

    @Test
    fun reactingAndUndoingUseTheReturnedCountsInTheSharedCache() = runBlocking {
        val writer = actions()
        val id = FakeMy.id(1)
        val thread = ThreadRepository(cache)
        assertEquals(TimelineLoad.Loaded, writer.act(context, SocialAction(ActionKind.REACT, id, "👍")))
        val added = checkNotNull(thread.post(context, id).first()).post
        assertEquals(4, added.reactions.single().count)
        assertEquals("👍", added.reaction)
        val undo = checkNotNull(added.reactions.single().action(id))
        assertEquals(TimelineLoad.Loaded, writer.act(context, undo))
        val remaining = checkNotNull(thread.post(context, id).first()).post
        assertEquals(3, remaining.reactions.single().count)
        assertNull(remaining.reaction)
        assertNull(thread.post(other.context, id).first())
    }

    @Test
    fun aFavouriteSurvivesRestartAndRetriesWithTheOriginalKey() = runBlocking<Unit> {
        val action = SocialAction(ActionKind.FAVOURITE, FakeMy.id(1))
        val writer = actions()
        assertEquals(TimelineLoad.Loaded, writer.act(context, action))
        assertTrue(writer.pending(other.context).first().isEmpty())
        val pending = writer.pending(context).first().single()
        assertEquals(action, pending.action)
        assertFalse(writer.send(pending.id))
        posts.resume()
        assertEquals(List(2) { context.key to "action:${pending.id}" }, scheduled)
        status = HttpStatusCode.Created
        val reopened = actions()
        assertTrue(reopened.send(pending.id))
        assertTrue(reopened.pending(context).first().isEmpty())
        assertTrue(reopened.send(pending.id))
        assertEquals(listOf(pending.id, pending.id), requests.map { it.first })
    }

    @Test
    fun aReversedFollowSupersedesAnOfflineRequestAndExpiresWithoutSending() = runBlocking<Unit> {
        val writer = actions()
        val action = SocialAction(ActionKind.FOLLOW, FakeMy.id(1))
        writer.act(context, action)
        val first = writer.pending(context).first().single()
        writer.act(context, action.copy(kind = ActionKind.UNFOLLOW))
        assertTrue(writer.send(first.id))
        now += 86_400_000
        val expired = writer.pending(context).first().single()
        assertTrue(expired.failed)
        assertEquals(ActionKind.UNFOLLOW, expired.action.kind)
        assertTrue(writer.send(expired.id))
        assertTrue(requests.isEmpty())
        writer.retry(other.context, expired.id)
        writer.discard(other.context, expired.id)
        assertEquals(expired, writer.pending(context).first().single())
        writer.retry(context, expired.id)
        val next = writer.pending(context).first().single()
        assertFalse(next.failed)
        assertNotEquals(expired.id, next.id)
        accounts.signOut(account)
        assertTrue(writer.pending(context).first().isEmpty())
        val afterRevocation = requests.size
        assertTrue(writer.send(next.id))
        assertEquals(afterRevocation, requests.size)
    }

    @Test
    fun refusalRollsBackTheOptimisticActionAndCanBeDiscarded() = runBlocking<Unit> {
        val writer = actions()
        writer.act(context, SocialAction(ActionKind.FAVOURITE, FakeMy.id(1)))
        val id = writer.pending(context).first().single().id
        status = HttpStatusCode.Forbidden
        assertTrue(writer.send(id))
        val failed = writer.pending(context).first().single()
        assertTrue(failed.failed)
        assertEquals("No permission", failed.reason)
        writer.discard(context, id)
        assertTrue(writer.pending(context).first().isEmpty())
    }

    @Test
    fun aShareCopiesBeforeAccountChoiceAndLeavesTheShownAccountAndOtherDraftsAlone() = runBlocking<Unit> {
        val shares = ShareRepository(storage, accounts)
        val ordinary = PostDraft("unfinished")
        posts.save(other.context, null, ordinary)
        val shown = accounts.shown.first()
        val input = SharedContent("image/*", "https://example.social", listOf("content://photos/one"), false)
        val key = shares.receive(input)
        assertEquals(1, storage.directory(key).listFiles()?.size)
        assertTrue(scheduled.isEmpty())
        shares.assign(key, other.context)
        assertNull(posts.load(context, key))
        val draft = checkNotNull(posts.load(other.context, key))
        assertEquals(input.text, draft.text)
        val file = storage.file(other.context.key, draft.media.single().id)
        assertEquals("copied on receipt", file.readText())
        assertTrue(scheduled.isEmpty())
        val id = posts.enqueue(other.context, null, draft, key)
        assertEquals(listOf(other.context.key to id), scheduled)
        assertNull(posts.observe(other.context).first().single().replyId)
        assertNull(posts.load(other.context, key))
        assertEquals(ordinary, posts.load(other.context, null))
        assertTrue(file.isFile)
        assertEquals(shown, accounts.shown.first())
    }

    @Test
    fun cancellingOrRejectingAShareDoesNotLeaveItsCopiesOrQueueAPost() = runBlocking<Unit> {
        val shares = ShareRepository(storage, accounts)
        val parent = checkNotNull(storage.directory(context.key).parentFile)
        val image = "content://photos/one"
        val key = shares.receive(SharedContent("image/png", "", listOf(image), false))
        shares.cancel(key)
        assertFalse(storage.directory(key).exists())
        assertNull(queue.posts().draft(key, ""))
        val invalid = SharedContent("image/*", "", listOf(image, "content://photos/unsupported"), true)
        assertTrue(runCatching { shares.receive(invalid) }.isFailure)
        assertTrue(parent.walk().none { it.isFile })
        val large = runCatching { storage.copy("stage", "image/png", "1234".byteInputStream(), maxBytes = 3) }
        assertTrue(large.exceptionOrNull() is ShareTooLarge)
        assertTrue(parent.walk().none { it.isFile })
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun aShareLeftForADayIsDeletedAndNothingElse() = runBlocking<Unit> {
        val shares = ShareRepository(storage, accounts)
        val photo = SharedContent("image/png", "", listOf("content://photos/one"), false)
        val left = shares.receive(photo)
        val text = shares.receive(SharedContent("text/plain", "A link", emptyList(), false))
        val now = System.currentTimeMillis()
        val chosen = shares.receive(photo)
        shares.assign(chosen, context)
        posts.save(context, null, PostDraft("unfinished"))
        shares.sweep(now)
        assertNotNull(queue.posts().draft(left, ""))
        shares.sweep(now + 25 * 60 * 60 * 1000)
        for (key in listOf(left, text)) {
            assertNull(queue.posts().draft(key, ""))
            assertFalse(storage.directory(key).exists())
        }
        val draft = checkNotNull(posts.load(context, chosen))
        assertTrue(storage.file(context.key, draft.media.single().id).isFile)
        assertNotNull(posts.load(context, null))
    }

    @Test
    fun textAndMediaSharesAcceptOnlySupportedContent() {
        val text = SharedContent("text/plain", "A link", emptyList(), false)
        val media = SharedContent("*/*", "", listOf("content://docs/a", "content://docs/b"), true)
        assertTrue(media.accepts("video/mp4"))
        assertTrue(media.accepts("audio/mpeg"))
        assertFalse(media.accepts("application/pdf"))
        assertThrows(IllegalArgumentException::class.java) { text.copy(text = " ") }
        assertThrows(IllegalArgumentException::class.java) { text.copy(text = "a\u0000b") }
        assertThrows(IllegalArgumentException::class.java) { media.copy(files = listOf("file:///private")) }
        assertThrows(IllegalArgumentException::class.java) { media.copy(files = List(5) { "content://docs/$it" }) }
        assertThrows(IllegalArgumentException::class.java) { media.copy(multiple = false) }
    }

    @Test
    fun remoteMediaKeepsItsDescriptionAndOnlyMovesFocusWhenChanged() = runBlocking<Unit> {
        val id = FakeMy.id(99)
        val image = DraftMedia(id, "image", "Sunset", id, DraftFocus(-0.5, 0.5), DraftFocus())
        status = HttpStatusCode.Created
        val request = posts.enqueue(context, null, PostDraft("Dusk", media = listOf(image)))
        assertTrue(posts.send(request))
        val update = requests.single { it.first == "$request:focus:$id" }.second
        assertTrue(update.contains("0.5") && update.contains("-0.5"))
        assertTrue(requests.last().second.contains("Sunset"))
        requests.clear()
        val same = image.copy(storedFocus = image.focus)
        assertTrue(posts.send(posts.enqueue(context, null, PostDraft("Dusk", media = listOf(same)))))
        assertTrue(requests.none { it.first?.contains(":focus:") == true })
    }

    @Test
    fun lostAnswerAndRecoveryKeepTheSameStatusRequest() = runBlocking<Unit> {
        val draft = PostDraft("hi", "warning", "en", PostVisibility.PRIVATE)
        posts.save(context, null, draft)
        val id = posts.enqueue(context, null, draft)
        assertNull(posts.load(context, null))
        assertTrue(posts.observe(other.context).first().isEmpty())
        assertFalse(posts.send(id))
        posts.resume()
        assertEquals(listOf(context.key to id, context.key to id), scheduled)
        status = HttpStatusCode.Created
        assertTrue(posts.send(id))
        assertTrue(posts.send(id))
        assertEquals(2, requests.size)
        assertEquals(id, requests.first().first)
        assertEquals(requests.first(), requests.last())
        assertTrue(requests.first().second.contains("\"visibility\":\"private\""))
        assertTrue(posts.observe(context).first().isEmpty())
        assertEquals(FakeMy.id(1), TimelineRepository(cache).posts(context, HomeTimeline).first().single().id)
    }

    @Test
    fun refusedPostCanBeEditedWithoutOverwritingTheNormalDraftOrPreservingAStaleDecision() = runBlocking<Unit> {
        val first = PostDraft("rejected")
        val id = posts.enqueue(context, null, first)
        val key = "unsent:$id"
        assertNull(posts.load(context, key))
        status = HttpStatusCode(422, "Unprocessable Entity")
        assertTrue(posts.send(id))
        assertNull(posts.load(other.context, key))
        val held = checkNotNull(posts.load(context, key))
        assertEquals("ref", held.refusalId)
        val unrelated = PostDraft("different")
        posts.save(context, null, unrelated)
        posts.save(context, key, held.copy(text = "edited"))
        val edited = checkNotNull(posts.load(context, key))
        assertNull(edited.refusalId)
        assertEquals("edited", edited.text)
        val replacement = posts.enqueue(context, null, edited, key)
        assertNotEquals(id, replacement)
        assertEquals(replacement, posts.observe(context).first().single().id)
        assertNull(posts.load(context, key))
        assertEquals(unrelated, posts.load(context, null))
        status = HttpStatusCode.Created
        assertTrue(posts.send(replacement))
        assertTrue(posts.observe(context).first().isEmpty())
    }

    @Test
    fun redraftDoesNotReplaceOtherDraftsOrScheduleDeliveryBeforeConfirmation() = runBlocking<Unit> {
        posts.save(context, null, PostDraft("unrelated"))
        val copy = PostDraft("copy")
        val key = posts.redraft(context, "parent", copy)
        posts.resume()
        val saved = posts.observe(context).first().single()
        assertEquals(PostFailure.DRAFT, saved.failure)
        assertEquals("parent", saved.replyId)
        posts.retry(context, saved.id)
        assertEquals(copy, posts.load(context, key))
        assertEquals("unrelated", posts.load(context, null)?.text)
        assertTrue(scheduled.isEmpty())
        posts.discardDraft(context, key)
        assertTrue(posts.observe(context).first().isEmpty())
    }

    @Test
    fun expiryDoesNotRequireConnectivityAndOnlyExplicitRetryStartsOver() = runBlocking<Unit> {
        val draft = PostDraft("offline", language = "en")
        val id = posts.enqueue(context, null, draft)
        now += 24 * 60 * 60 * 1000L
        assertEquals(PostFailure.EXPIRED, posts.observe(context).first().single().failure)
        assertTrue(posts.send(id))
        assertTrue(requests.isEmpty())
        posts.retry(context, id)
        val retry = posts.observe(context).first().single()
        assertNotEquals(id, retry.id)
        assertEquals(draft, retry.draft)
        assertNull(retry.failure)
        status = HttpStatusCode.Forbidden
        assertTrue(posts.send(retry.id))
        val failure = posts.observe(context).first().single()
        assertEquals(PostFailure.REJECTED, failure.failure)
        assertEquals("No permission", failure.reason)
        posts.discard(context, failure.id)
        assertTrue(posts.observe(context).first().isEmpty())
    }

    @Test
    fun multipartRetriesAreIdenticalAndSignOutRemovesOnlyThisAccountsFilesAndJobs() = runBlocking<Unit> {
        val media = posts.importMedia(context, "audio/mpeg", "a track".byteInputStream())
        val file = storage.file(context.key, media.id)
        val draft = PostDraft("music", media = listOf(media.copy(description = "song")))
        posts.save(context, "reply", draft)
        assertEquals(draft, posts.load(context, "reply"))
        assertNull(posts.load(context, null))
        assertNull(posts.load(other.context, "reply"))
        posts.save(context, "reply", PostDraft("no more music"))
        assertFalse(file.exists())
        val image = posts.importMedia(context, "image/png", "an image".byteInputStream())
        val id = posts.enqueue(context, null, PostDraft("photo", media = listOf(image)))
        posts.enqueue(other.context, null, PostDraft("still here"))
        assertFalse(posts.send(id))
        assertFalse(posts.send(id))
        assertEquals(2, requests.size)
        assertEquals(requests.first(), requests.last())
        assertNotEquals(id, requests.first().first)
        assertTrue(requests.first().second.contains("an image"))
        accounts.signOut(account)
        assertEquals(listOf(context.key), cancelled)
        assertNull(posts.load(context, "reply"))
        assertTrue(posts.observe(context).first().isEmpty())
        assertFalse(storage.file(context.key, image.id).exists())
        assertEquals("still here", posts.observe(other.context).first().single().draft.text)
    }
}

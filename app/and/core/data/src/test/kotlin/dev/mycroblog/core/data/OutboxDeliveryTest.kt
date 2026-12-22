package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.Delivery
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.ThreadRole
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Everything a person confirms in the composer goes through the durable queue, one step after the other. */
class OutboxDeliveryTest {
    @get:Rule val folder = TemporaryFolder()

    private class Call(val name: String, val key: String?, val version: String?)

    private val account = SignedInAccount("https://example.social", "user", "alice", "Alice")
    private val context = account.context
    private val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
    private val cache = inMemoryStore()
    private val calls = mutableListOf<Call>()
    private val transfers = mutableListOf<Long>()
    private val scheduled = mutableListOf<String>()
    private val stopped = mutableListOf<String>()
    private var visible = true
    private var now = 1_000L
    private val draftId = FakeMy.id(50)

    /** Takes over the answer to a call by its name. */
    private val answers = mutableMapOf<String, suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData?>()
    private val my = FakeMy()
    private val engine = MockEngine { request ->
        val path = request.url.encodedPath.removePrefix("/api/v1")
        val name = "${request.method.value} ${path.replace(Regex("/[0-9a-f-]{36}"), "/id")}"
        calls += Call(name, request.headers["Idempotency-Key"], request.headers["If-Match"])
        answers[name]?.invoke(this, request)?.let { return@MockEngine it }
        when {
            name.endsWith("/publish") || name == "POST /statuses" -> respond(
                my.answered(1).toString(),
                HttpStatusCode.Created,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )

            name == "GET /drafts" -> json("""{"items":[]}""")

            name.contains("/drafts") -> json(
                """{"id":"$draftId","created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z",""" +
                    """"text":"Body","spoiler_text":"","sensitive":false,"visibility":"public","media":[]}""",
                "\"v${calls.count { it.name.startsWith("P") }}\"",
            )

            name == "PUT /statuses/id" -> json(my.answered(1).toString())

            else -> respond("""{"type":"about:blank","title":"Gone","status":404}""", HttpStatusCode.NotFound)
        }
    }

    private fun MockRequestHandleScope.json(body: String, etag: String = "\"v\"") = respond(
        body,
        HttpStatusCode.OK,
        headersOf(
            HttpHeaders.ContentType to listOf("application/json"),
            HttpHeaders.ETag to listOf(etag),
        ),
    )

    private lateinit var preferences: ReaderPreferences
    private lateinit var storage: OutboxStorage
    private lateinit var posts: PostRepository

    @Before
    fun open() = runBlocking<Unit> {
        val scheduler = object : PostScheduler {
            override suspend fun schedule(context: String, id: String) {
                scheduled += id
            }

            override suspend fun transfer(context: String, id: String, bytes: Long): Boolean {
                transfers += bytes
                return visible
            }

            override suspend fun stop(id: String) {
                stopped += id
            }
        }
        storage = OutboxStorage(queue, folder.newFolder(), scheduler)
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit {
            it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(account))
        }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val readers = ReaderRepository(engine, preferences.store)
        val accounts = AccountRepository(
            engine,
            preferences.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            cache,
            readers,
            CountingRevocations(),
            storage,
        )
        val timelines = TimelineSync(engine, cache, readers, accounts)
        val drafts = DraftRepository(engine, accounts, storage, cache, timelines)
        posts =
            PostRepository(engine, accounts, timelines, ThreadSync(engine, cache, accounts), storage, drafts) { now }
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        queue.close()
        cache.close()
        engine.close()
    }

    private fun writes() = calls.filter { !it.name.startsWith("GET") }
    private fun lose(name: String) {
        answers[name] = { throw IOException("the answer is lost") }
    }

    private val article =
        PostDraft("Body", article = ArticleDraft("Title"), serverDraftId = draftId, serverVersion = "\"v0\"")

    @Test
    fun aPublishWhoseAnswerIsLostIsRepeatedWithItsKeyAndNeverSavedAgain() = runBlocking<Unit> {
        posts.save(context, null, article)
        val id = posts.enqueue(context, null, article)
        assertNull(posts.load(context, null))
        lose("POST /drafts/id/publish")
        assertFalse(posts.send(id))
        answers.clear()
        assertTrue(posts.send(id))
        assertEquals(
            listOf("PUT /drafts/id", "POST /drafts/id/publish", "POST /drafts/id/publish"),
            writes().map { it.name },
        )
        assertEquals("\"v0\"", writes().first().version)
        assertEquals(listOf("$id:save", "$id:publish", "$id:publish"), writes().map { it.key })
        assertTrue(posts.observe(context).first().isEmpty())
        assertEquals(FakeMy.id(1), TimelineRepository(cache).posts(context, HomeTimeline).first().single().id)
    }

    @Test
    fun aScheduleCreatesTheDraftOnceAndRepeatsOnlyTheScheduleAfterTheProcessEnds() = runBlocking<Unit> {
        val id = posts.enqueue(context, null, PostDraft("Later"), delivery = Delivery(DeliveryKind.SCHEDULE, 9_000))
        assertEquals(Delivery(DeliveryKind.SCHEDULE, 9_000), posts.observe(context).first().single().delivery)
        lose("PUT /drafts/id/schedule")
        assertFalse(posts.send(id))
        answers.clear()
        assertTrue(posts.send(id))
        assertEquals(
            listOf("POST /drafts", "PUT /drafts/id/schedule", "PUT /drafts/id/schedule"),
            writes().map { it.name },
        )
        assertTrue(posts.observe(context).first().isEmpty())
    }

    @Test
    fun aScheduleWhoseTimeHasPassedIsNotSent() = runBlocking<Unit> {
        val id = posts.enqueue(context, null, PostDraft("Late"), delivery = Delivery(DeliveryKind.SCHEDULE, 2_000))
        now = 2_000
        assertTrue(posts.send(id))
        assertTrue(calls.isEmpty())
        assertEquals(PostFailure.SCHEDULE, posts.observe(context).first().single().failure)
    }

    @Test
    fun aDraftChangedElsewhereIsKeptAsAConflict() = runBlocking<Unit> {
        answers["PUT /drafts/id"] = { respond("", HttpStatusCode.PreconditionFailed) }
        val id = posts.enqueue(context, null, article, delivery = Delivery(DeliveryKind.SAVE))
        assertTrue(posts.send(id))
        assertEquals(PostFailure.CONFLICT, posts.observe(context).first().single().failure)
        assertEquals(article, posts.load(context, "unsent:$id"))
    }

    @Test
    fun anEditReplacesThePostInTheStore() = runBlocking<Unit> {
        posts.send(posts.enqueue(context, null, PostDraft("First")))
        my.contents[1] = "<p>Second</p>"
        val draft = PostDraft("Second", spoilerText = "Note", editedPostId = FakeMy.id(1))
        assertTrue(posts.send(posts.enqueue(context, null, draft, delivery = Delivery(DeliveryKind.EDIT))))
        val post = checkNotNull(ThreadRepository(cache).post(context, FakeMy.id(1)).first())
        assertTrue(post.content.toString().contains("Second"))
    }

    @Test
    fun onlyALargeUploadIsATransferAndWorkManagerSendsWhenTheSystemRefusesIt() = runBlocking<Unit> {
        val large = ByteArray(11 * 1024 * 1024)
        suspend fun video() =
            PostDraft("Video", media = listOf(posts.importMedia(context, "video/mp4", large.inputStream())))
        posts.enqueue(context, null, PostDraft("Text"))
        assertTrue(transfers.isEmpty())
        posts.enqueue(context, null, video())
        assertEquals(listOf(large.size.toLong()), transfers)
        assertEquals(1, scheduled.size)
        visible = false
        val refused = posts.enqueue(context, null, video())
        assertEquals(refused, scheduled.last())
    }

    @Test
    fun aCancelledPostStaysAsAnUnsentDraft() = runBlocking<Unit> {
        val id = posts.enqueue(context, null, PostDraft("Wait"))
        posts.cancel(context, id)
        assertEquals(listOf(id), stopped)
        assertTrue(posts.send(id))
        assertTrue(calls.isEmpty())
        val row = posts.observe(context).first().single()
        assertEquals(PostFailure.DRAFT, row.failure)
        assertEquals("Wait", row.draft.text)
    }

    @Test
    fun aReplyToAReplyAppearsInTheOpenThreadOfThePostAboveIt() = runBlocking<Unit> {
        // 10 is the open thread, 11 a reply to it, 12 another. The new post 1 answers 11.
        my.inReplyTo += mapOf(11 to 10, 12 to 10)
        my.post("local", 1)
        val thread = ThreadSync(threadEngine(), cache)
        thread.refresh(context, FakeMy.id(10))
        val id = posts.enqueue(context, FakeMy.id(11), PostDraft("A reply to a reply"))
        assertTrue(posts.send(id))
        val stored = ThreadRepository(cache).thread(context, FakeMy.id(10)).first().posts
        assertEquals(listOf(10, 11, 1, 12).map(FakeMy::id), stored.map { it.id })
        assertEquals(ThreadRole.DESCENDANT, stored[2].role)
        assertEquals(2, stored[2].depth)
    }

    private fun threadEngine() = MockEngine { request ->
        val replies = listOf(11, 12).map(my::answered)
        val focus = FakeMy.status(10)
        if (request.url.encodedPath.endsWith("/context")) {
            json("""{"ancestors":[],"descendants":$replies}""")
        } else {
            json(focus.toString())
        }
    }
}

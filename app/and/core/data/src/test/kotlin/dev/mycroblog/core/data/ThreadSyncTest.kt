package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.StoredThread
import dev.mycroblog.core.model.ThreadFailure
import dev.mycroblog.core.model.ThreadLoad
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.model.TimelinePost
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [ThreadSync] keeps a post's thread in the store (ADR-0008 §2): its posts are the records the timelines show, a
 * refresh reads `GET /statuses/{id}` and its context again and writes only when both answer, a post that is gone
 * deletes its stored thread, and the store keeps the 50 threads read last.
 */
class ThreadSyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val my = FakeMy()
    private val database = inMemoryStore()
    private lateinit var preferences: ReaderPreferences
    private lateinit var launch: Launch
    private val address = ServerAddress.parse("example.social")!!
    private val context = ReaderContext(address.origin)

    private fun <T> test(block: suspend () -> T): T = runBlocking {
        preferences = ReaderPreferences(folder.newFolder())
        launch = Launch(my.engine, database, preferences)
        launch.readers.choose(address)
        block()
    }

    @After
    fun close() {
        runBlocking { if (::preferences.isInitialized) preferences.close() }
        database.close()
    }

    private suspend fun refresh(n: Int): ThreadLoad = launch.threadSync.refresh(context, FakeMy.id(n))

    private suspend fun stored(n: Int): StoredThread = launch.threads.thread(context, FakeMy.id(n)).first()

    /** The stored thread of post [n] as each post's number, role and depth. */
    private suspend fun order(n: Int): List<Triple<String, ThreadRole, Int>> =
        stored(n).posts.map { Triple(it.id, it.role, it.depth) }

    private suspend fun timelinePost(n: Int): TimelinePost =
        launch.timelines.posts(context, PublicTimeline.LOCAL).first().single { it.id == FakeMy.id(n) }

    /** Post [n] as my answers it now, as a post of the timelines. */
    private fun answered(n: Int): TimelinePost =
        ApiJson.decodeFromString(Status.serializer(), my.answered(n).toString()).toTimelinePost()

    private fun entry(n: Int, role: ThreadRole, depth: Int) = Triple(FakeMy.id(n), role, depth)

    /** The answer [respond] to the request for the post when [post], and to its context when [context]. */
    private fun failing(
        post: Boolean,
        context: Boolean,
        respond: suspend MockRequestHandleScope.() -> HttpResponseData,
    ): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData? = { request ->
        val isContext = request.url.encodedPath.endsWith("/context")
        if ((isContext && context) || (!isContext && post)) respond() else null
    }

    private fun MockRequestHandleScope.problem(status: HttpStatusCode, vararg headers: Pair<String, String>) = respond(
        """{"type":"about:blank","title":"${status.description}","status":${status.value}}""",
        status,
        headersOf(
            *(
                listOf(HttpHeaders.ContentType to listOf("application/problem+json")) +
                    headers.map { it.first to listOf(it.second) }
                ).toTypedArray(),
        ),
    )

    @Test
    fun aThreadIsStoredInTheOrderOfItsContext() = test {
        val (root) = my.post("local", 1)
        val first = my.reply(root)
        val second = my.reply(first)
        val third = my.reply(root)

        assertEquals(ThreadLoad.Loaded, refresh(first))

        assertEquals(
            listOf(
                entry(root, ThreadRole.ANCESTOR, 0),
                entry(first, ThreadRole.FOCUS, 0),
                entry(second, ThreadRole.DESCENDANT, 1),
            ),
            order(first),
        )
        assertTrue("a refreshed thread does not say it is loaded", stored(first).loaded)

        assertEquals(ThreadLoad.Loaded, refresh(root))
        assertEquals(
            listOf(
                entry(root, ThreadRole.FOCUS, 0),
                entry(first, ThreadRole.DESCENDANT, 1),
                entry(second, ThreadRole.DESCENDANT, 2),
                entry(third, ThreadRole.DESCENDANT, 1),
            ),
            order(root),
        )
        assertEquals(
            "the stored posts of the thread are not those my answered",
            listOf(root, first, second, third).map(::answered),
            stored(root).posts.map { it.post },
        )
    }

    @Test
    fun aPostChangedInTheThreadShowsChangedInTheTimeline() = test {
        my.post("local", 3)
        launch.sync.refresh(context, PublicTimeline.LOCAL)
        val post = my.timelines.getValue("local")[1]
        my.reply(post)
        val before = timelinePost(post)
        my.contents[post] = "<p>changed in the thread</p>"
        assertNotEquals(before.content, answered(post).content)

        assertEquals(ThreadLoad.Loaded, refresh(post))

        assertEquals("the timeline does not show the post as its thread read it", answered(post), timelinePost(post))
        assertEquals(answered(post), stored(post).posts.single { it.role == ThreadRole.FOCUS }.post)
    }

    @Test
    fun aRefreshReadsTheRepliesAddedSince() = test {
        val (root) = my.post("local", 1)
        val first = my.reply(root)
        refresh(root)
        val second = my.reply(first)
        val third = my.reply(root)
        my.statusRequests.clear()

        assertEquals(ThreadLoad.Loaded, refresh(root))

        assertEquals(
            listOf(
                entry(root, ThreadRole.FOCUS, 0),
                entry(first, ThreadRole.DESCENDANT, 1),
                entry(second, ThreadRole.DESCENDANT, 2),
                entry(third, ThreadRole.DESCENDANT, 1),
            ),
            order(root),
        )
        assertTrue(
            "a refresh did not read the post and its context again: ${my.statusRequests}",
            my.statusRequests.containsAll(
                listOf("/api/v1/statuses/${FakeMy.id(root)}", "/api/v1/statuses/${FakeMy.id(root)}/context"),
            ),
        )
    }

    @Test
    fun aRefreshWithAFailedRequestWritesNothing() = test {
        my.post("local", 3)
        launch.sync.refresh(context, PublicTimeline.LOCAL)
        val post = my.timelines.getValue("local")[0]
        my.reply(post)
        refresh(post)
        val thread = stored(post)
        val shown = timelinePost(post)
        my.contents[post] = "<p>changed</p>"
        my.reply(post)

        for ((failed, answer) in listOf(
            "the post" to failing(post = true, context = false) { throw IOException("reset") },
            "the context" to failing(post = false, context = true) { throw IOException("reset") },
        )) {
            my.statusAnswer = answer
            assertEquals("when $failed has no answer", ThreadLoad.Failed(ThreadFailure.NoAnswer), refresh(post))
            assertEquals("a refresh where $failed has no answer changed the thread", thread, stored(post))
            assertEquals("a refresh where $failed has no answer changed the timeline", shown, timelinePost(post))
        }
    }

    @Test
    fun aFirstRefreshWithAFailedContextLeavesTheThreadUnloaded() = test {
        val (post) = my.post("local", 1)
        launch.sync.refresh(context, PublicTimeline.LOCAL)
        my.reply(post)
        my.statusAnswer = failing(post = false, context = true) { problem(HttpStatusCode.ServiceUnavailable) }

        assertEquals(ThreadLoad.Failed(ThreadFailure.Problem("Service Unavailable")), refresh(post))

        val thread = stored(post)
        assertFalse("a thread whose context failed says it is loaded", thread.loaded)
        assertEquals(listOf(entry(post, ThreadRole.FOCUS, 0)), order(post))
    }

    @Test
    fun aPostThatIsGoneDeletesItsStoredThread() = test {
        val (root) = my.post("local", 1)
        val reply = my.reply(root)
        for ((gone, answer) in listOf(
            "the post" to failing(post = true, context = false) { problem(HttpStatusCode.NotFound) },
            "the context" to failing(post = false, context = true) { problem(HttpStatusCode.NotFound) },
        )) {
            my.statusAnswer = null
            assertEquals(ThreadLoad.Loaded, refresh(root))
            assertTrue(stored(root).loaded)
            my.statusAnswer = answer

            assertEquals("a 404 of $gone", ThreadLoad.Failed(ThreadFailure.Gone), refresh(root))

            val thread = stored(root)
            assertFalse("the thread of a post whose $gone is gone says it is loaded", thread.loaded)
            assertTrue(
                "the thread of a post whose $gone is gone still holds its reply",
                thread.posts.none { it.id == FakeMy.id(reply) },
            )
        }
    }

    @Test
    fun anIdThatIsNoPostOfMyIsGone() = test {
        assertEquals(ThreadLoad.Failed(ThreadFailure.Gone), launch.threadSync.refresh(context, "not-a-post"))
    }

    @Test
    fun aRateLimitRetriesAfterItsSecondsAndKeepsTheThread() = test {
        val (root) = my.post("local", 1)
        my.reply(root)
        refresh(root)
        val thread = stored(root)
        my.reply(root)
        my.statusAnswer = failing(post = true, context = true) {
            problem(HttpStatusCode.TooManyRequests, HttpHeaders.RetryAfter to "120")
        }
        val before = System.currentTimeMillis()
        val load = refresh(root)
        val after = System.currentTimeMillis()

        val failure = (load as? ThreadLoad.Failed)?.failure as? ThreadFailure.RateLimited
        assertTrue("a 429 with Retry-After: 120 is $load", failure != null)
        val at = failure!!.retryAtMillis
        assertTrue(
            "Retry-After: 120 at $before..$after is retried at $at",
            at != null && at in before + 120_000..after + 120_000,
        )
        assertEquals("a rate-limited refresh changed the thread", thread, stored(root))
    }

    @Test
    fun pruningKeepsThe50ThreadsReadLastAndTheirPosts() = test {
        // Posts in no stored timeline, each with a reply: only their threads hold them.
        val roots = my.post("local", 51).reversed()
        val replies = roots.associateWith { my.reply(it) }
        for (root in roots) {
            assertEquals(ThreadLoad.Loaded, refresh(root))
            // Threads read one after another, each at a later time than the one before.
            Thread.sleep(2)
        }

        launch.sync.prune()

        val oldest = roots.first()
        assertFalse("the thread read first of 51 was kept", stored(oldest).loaded)
        assertNull(
            "a reply only the pruned thread held was kept",
            launch.threads.post(context, FakeMy.id(replies.getValue(oldest))).first(),
        )
        for (root in roots.drop(1)) {
            val thread = stored(root)
            assertTrue("the thread of post $root, one of the 50 read last, was pruned", thread.loaded)
            assertEquals(
                "the thread of post $root lost a post",
                listOf(FakeMy.id(root), FakeMy.id(replies.getValue(root))),
                thread.posts.map { it.id },
            )
        }
    }
}

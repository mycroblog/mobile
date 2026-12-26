package dev.mycroblog.core.data

import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.Collections
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotificationRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = inMemoryStore()
    private val context = ReaderContext("https://example.social", "reader")
    private val other = context.copy(accountId = "other")
    private lateinit var preferences: ReaderPreferences
    private lateinit var timelines: TimelineSync
    private lateinit var notifications: NotificationRepository
    private var count = 37
    private val read = Collections.synchronizedList(mutableListOf<String>())
    private val cursor = FakeMy.cursorAfter(2)
    private var markers = 0
    private val refused = mutableSetOf<String>()

    /** Whether the server changes several notifications in one request, as from 0.4.1 on. */
    private var together = true
    private val gone = mutableSetOf<String>()
    private val bodies = mutableListOf<String>()
    private val engine = MockEngine { request ->
        val path = request.url.encodedPath
        if (path in refused) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
        val body = when (path) {
            "/api/v1/notifications/${FakeMy.id(4)}" -> item(4, "mention").toString()

            "/api/v1/notifications/${FakeMy.id(1)}" -> item(1, "follow").toString()

            "/api/v1/notifications/${FakeMy.id(5)}" -> return@MockEngine respond("", HttpStatusCode.NotFound)

            "/api/v1/notifications/marker" -> if (request.method == HttpMethod.Put) {
                count = 1
                """{"unread_count":1,"last_read_id":"${FakeMy.id(2)}"}"""
            } else {
                markers++
                """{"unread_count":$count}"""
            }

            "/api/v1/notifications/read", "/api/v1/notifications/dismiss" -> {
                val body = request.body.toByteArray().decodeToString()
                read += path
                if (!together || gone.any { it in body }) return@MockEngine respond("", HttpStatusCode.NotFound)
                bodies += body
                count -= Json.parseToJsonElement(body).jsonObject.getValue("ids").jsonArray.size
                return@MockEngine respond("", HttpStatusCode.NoContent)
            }

            "/api/v1/notifications/requests/summary" -> """{"notifications_count":5,"accounts_count":2}"""

            "/api/v1/follow_requests" -> """{"items":[${FakeMy.status(1).getValue("account")}]}"""

            "/api/v1/interaction_requests" -> """{"items":[]}"""

            "/api/v1/notifications" -> if (FakeMy.queryValue(request, "cursor") == cursor) {
                """{"items":[${item(1, "follow")}]}"""
            } else {
                """{"items":[${item(3, "mention")},${item(2, "boost")}],"next_cursor":"$cursor"}"""
            }

            else -> {
                read += path
                if (gone.any { it in path }) return@MockEngine respond("", HttpStatusCode.NotFound)
                count--
                return@MockEngine respond("", HttpStatusCode.NoContent)
            }
        }
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun item(n: Int, type: String): JsonObject = buildJsonObject {
        val post = FakeMy.status(n)
        put("id", FakeMy.id(n))
        put("type", type)
        put("created_at", post.getValue("created_at"))
        put("account", post.getValue("account"))
        put("read", false)
        if (type != "follow") put("status", post)
    }

    @Before
    fun open() {
        preferences = ReaderPreferences(folder.newFolder())
        timelines = TimelineSync(engine, database, ReaderRepository(engine, preferences.store))
        notifications = NotificationRepository(engine, database, null, timelines)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    @Test
    fun pushBeforeStreamOrListResolvesTheRightPostOrAccountWithoutMarkingItRead() = runBlocking {
        val mention = checkNotNull(notifications.resolve(context, FakeMy.id(4)))
        assertEquals(FakeMy.id(4), mention.post?.id)
        assertFalse(mention.read)
        val follow = checkNotNull(notifications.resolve(context, FakeMy.id(1)))
        assertNull(follow.post)
        assertTrue(follow.account != null)
        assertTrue(notifications.items(other).first().isEmpty())
        assertNull(notifications.resolve(context, FakeMy.id(5)))
        assertNull(notifications.resolve(context, "/not-a-notification"))
        assertTrue(read.isEmpty())
    }

    @Test
    fun markThroughAndDismissUseTheServerMarkerAndOnlyThisReader() = runBlocking {
        notifications.refresh(context)
        notifications.loadOlder(context)
        notifications.refresh(other)
        assertEquals(TimelineLoad.Loaded, notifications.markThrough(context, FakeMy.id(2)))
        val items = notifications.items(context).first()
        assertFalse(items.first().read)
        assertTrue(items.drop(1).all { it.read })
        assertEquals(1, notifications.state(context).first().unreadCount)
        assertEquals(NotificationChange(), notifications.dismiss(context, listOf(FakeMy.id(3))))
        assertTrue(notifications.items(context).first().none { it.id == FakeMy.id(3) })
        assertEquals(0, notifications.state(context).first().unreadCount)
        assertEquals("/api/v1/notifications/${FakeMy.id(3)}/dismiss", read.single())
        assertTrue(notifications.items(other).first().all { !it.read })
    }

    @Test
    fun badgeCountsAllServerPagesAndOpeningOneLeavesTheOthersUnread() = runBlocking<Unit> {
        assertEquals(TimelineLoad.Loaded, notifications.refresh(context))
        assertEquals(StoredNotifications(true, true, count), notifications.state(context).first())
        assertEquals(TimelineLoad.Loaded, notifications.loadOlder(context))
        assertFalse(notifications.state(context).first().hasOlder)
        val before = notifications.items(context).first()
        assertEquals(listOf("mention", "boost", "follow"), before.map { it.type })
        assertNull(before.last().post)
        val actor = FakeMy.status(1).getValue("account").jsonObject.getValue("id").jsonPrimitive.content
        assertEquals(before.last().account, notifications.account(context, actor).first())
        assertEquals(NotificationChange(), notifications.markRead(context, listOf(FakeMy.id(2))))
        assertEquals(listOf("/api/v1/notifications/${FakeMy.id(2)}/read"), read)
        assertEquals(listOf(false, true, false), notifications.items(context).first().map { it.read })
        assertEquals(36, notifications.state(context).first().unreadCount)
        assertNull(notifications.account(other, actor).first())
        assertTrue(notifications.items(other).first().isEmpty())
    }

    @Test
    fun eachAccountHasItsOwnUnreadCountFromTheServerOrAPush() = runBlocking<Unit> {
        notifications.refresh(context)
        notifications.refreshUnread(other)
        assertEquals(mapOf(context.key to 37, other.key to 37), notifications.unread().first())
        assertTrue(notifications.items(other).first().isEmpty())
        assertFalse(notifications.state(other).first().loaded)

        notifications.pushed(other, 5)
        assertEquals(mapOf(context.key to 37, other.key to 5), notifications.unread().first())

        // Without an answer the last count stays.
        refused += "/api/v1/notifications/marker"
        notifications.refreshUnread(other)
        assertEquals(5, notifications.unread().first()[other.key])
        notifications.pushed(other, 0)
        assertEquals(0, notifications.unread().first()[other.key])
    }

    @Test
    fun liveNotificationsReuseTimelineRecordsAndSurviveCachePruning() = runBlocking<Unit> {
        notifications.refresh(context)
        val message = item(4, "favourite")
        val event = StreamEvent("notification", message.toString())
        repeat(2) { notifications.applyEvent(context, event) }
        timelines.prune()
        val stream = notifications.items(context)
        val before = stream.first()
        assertEquals(listOf("favourite", "mention", "boost"), before.map { it.type })
        val my = FakeMy()
        my.contents[4] = "<p>changed</p>"
        timelines.applyEvent(context, HomeTimeline, StreamEvent("status_update", my.answered(4).toString()))
        assertTrue(before.first().post?.content != stream.first().first().post?.content)
        val marker = """{"unread_count":7,"last_read_id":"${FakeMy.id(2)}","id":"${FakeMy.id(4)}"}"""
        notifications.applyEvent(context, StreamEvent("notifications_read", marker))
        assertEquals(listOf(true, false, true), stream.first().map { it.read })
        assertEquals(7, notifications.state(context).first().unreadCount)
        count = 7
        notifications.applyEvent(context, event)
        assertTrue(stream.first().first().read)
        timelines.applyEvent(context, HomeTimeline, StreamEvent("delete", """{"id":"${FakeMy.id(4)}"}"""))
        assertEquals(listOf("mention", "boost"), stream.first().map { it.type })
        database.timelines().deleteContext(context.key)
        assertEquals(StoredNotifications(), notifications.state(context).first())
        assertTrue(stream.first().isEmpty())
    }

    @Test
    fun aGroupIsReadWithOneMarkerAndOnlyWhatFailedShowsAsUnreadAgain() = runBlocking {
        notifications.refresh(context)
        notifications.loadOlder(context)
        markers = 0
        together = false
        refused += "/api/v1/notifications/${FakeMy.id(2)}/read"
        val change = notifications.markRead(context, listOf(3, 2, 1).map(FakeMy::id))
        assertEquals(setOf(FakeMy.id(2)), change.failed)
        assertTrue(change.failure != null)
        assertEquals(1, markers)
        assertEquals(listOf(true, false, true), notifications.items(context).first().map { it.read })
        refused.clear()
        assertEquals(NotificationChange(), notifications.markRead(context, change.failed.toList()))
        assertTrue(notifications.items(context).first().all { it.read })
    }

    @Test
    fun severalAreChangedInOneRequest() = runBlocking {
        notifications.refresh(context)
        notifications.loadOlder(context)
        val ids = listOf(3, 2, 1).map(FakeMy::id)
        assertEquals(NotificationChange(), notifications.markRead(context, ids))
        assertTrue(notifications.items(context).first().all { it.read })
        assertEquals(34, notifications.state(context).first().unreadCount)
        assertEquals(NotificationChange(), notifications.dismiss(context, ids.take(2)))
        assertEquals(ids.takeLast(1), notifications.items(context).first().map { it.id })
        assertEquals(listOf("/api/v1/notifications/read", "/api/v1/notifications/dismiss"), read)
        val sent = Json.parseToJsonElement(bodies.first()).jsonObject.getValue("ids").jsonArray
        assertEquals(ids, sent.map { it.jsonPrimitive.content })
    }

    @Test
    fun oneThatIsGoneDoesNotKeepTheOthersFromChanging() = runBlocking {
        notifications.refresh(context)
        notifications.loadOlder(context)
        gone += FakeMy.id(2)
        assertEquals(NotificationChange(), notifications.dismiss(context, listOf(3, 2).map(FakeMy::id)))
        assertEquals(listOf(FakeMy.id(1)), notifications.items(context).first().map { it.id })
        assertEquals(3, read.size)
    }

    @Test
    fun severalFailTogetherWhenTheServerIsNotThere() = runBlocking {
        notifications.refresh(context)
        refused += "/api/v1/notifications/read"
        val ids = listOf(3, 2).map(FakeMy::id)
        assertEquals(ids.toSet(), notifications.markRead(context, ids).failed)
        assertTrue(notifications.items(context).first().none { it.read })
        assertTrue(read.isEmpty())
    }

    @Test
    fun severalReadOnAnotherDeviceShowAsRead() = runBlocking {
        notifications.refresh(context)
        notifications.loadOlder(context)
        val event = """{"unread_count":7,"ids":["${FakeMy.id(3)}","${FakeMy.id(1)}"]}"""
        notifications.applyEvent(context, StreamEvent("notifications_read", event))
        assertEquals(listOf(true, false, true), notifications.items(context).first().map { it.read })
        assertEquals(7, notifications.state(context).first().unreadCount)
    }

    @Test
    fun aRequestListThatCannotBeReadStaysAsItWas() = runBlocking {
        assertEquals(NotificationRequests(), notifications.requests(context).first())
        notifications.refreshRequests(context)
        val known = notifications.requests(context).first()
        assertEquals(1, known.follows.size)
        assertEquals(5L, known.held)
        refused += REQUEST_PATHS
        notifications.refreshRequests(context)
        assertEquals(known, notifications.requests(context).first())
    }

    @Test
    fun aNoticeKeepsItsValuesForTheScreenToWord() = runBlocking {
        val failure = """{"draft_id":"${FakeMy.id(9)}","reason":"media_unavailable",
            "publish_at":"2026-12-24T09:00:00Z"}"""
        val message = JsonObject(
            item(6, "scheduled_status_failed") + ("scheduled_status_failure" to Json.parseToJsonElement(failure)),
        )
        notifications.refresh(context)
        notifications.applyEvent(context, StreamEvent("notification", message.toString()))
        val details = notifications.items(context).first().first { it.id == FakeMy.id(6) }.details
        assertEquals("media_unavailable", details.reason)
        assertEquals(Instant.parse("2026-12-24T09:00:00Z").toEpochMilliseconds(), details.date)
        assertEquals(FakeMy.id(9), details.draftId)
        assertNull(details.note)
    }

    private companion object {
        val REQUEST_PATHS = listOf(
            "/api/v1/notifications/requests/summary",
            "/api/v1/follow_requests",
            "/api/v1/interaction_requests",
        )
    }
}

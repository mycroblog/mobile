package dev.mycroblog.core.data

import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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
    private val read = mutableListOf<String>()
    private val cursor = FakeMy.cursorAfter(2)
    private val engine = MockEngine { request ->
        val path = request.url.encodedPath
        val body = when (path) {
            "/api/v1/notifications/${FakeMy.id(4)}" -> item(4, "mention").toString()

            "/api/v1/notifications/${FakeMy.id(1)}" -> item(1, "follow").toString()

            "/api/v1/notifications/${FakeMy.id(5)}" -> return@MockEngine respond("", HttpStatusCode.NotFound)

            "/api/v1/notifications/marker" -> if (request.method == HttpMethod.Put) {
                count = 1
                """{"unread_count":1,"last_read_id":"${FakeMy.id(2)}"}"""
            } else {
                """{"unread_count":$count}"""
            }

            "/api/v1/notifications" -> if (FakeMy.queryValue(request, "cursor") == cursor) {
                """{"items":[${item(1, "follow")}]}"""
            } else {
                """{"items":[${item(3, "mention")},${item(2, "boost")}],"next_cursor":"$cursor"}"""
            }

            else -> {
                read += path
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
        assertEquals(TimelineLoad.Loaded, notifications.dismiss(context, FakeMy.id(3)))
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
        assertEquals(TimelineLoad.Loaded, notifications.markRead(context, FakeMy.id(2)))
        assertEquals(listOf("/api/v1/notifications/${FakeMy.id(2)}/read"), read)
        assertEquals(listOf(false, true, false), notifications.items(context).first().map { it.read })
        assertEquals(36, notifications.state(context).first().unreadCount)
        assertNull(notifications.account(other, actor).first())
        assertTrue(notifications.items(other).first().isEmpty())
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
}

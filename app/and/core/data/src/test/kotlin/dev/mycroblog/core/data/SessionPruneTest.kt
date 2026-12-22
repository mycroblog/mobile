package dev.mycroblog.core.data

import dev.mycroblog.core.data.store.NOTIFICATIONS
import dev.mycroblog.core.data.store.NotificationEntity
import dev.mycroblog.core.data.store.NotificationStateEntity
import dev.mycroblog.core.data.store.PageEntity
import dev.mycroblog.core.data.store.PostEntity
import dev.mycroblog.core.data.store.READER_MARGIN
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.data.store.ThreadEntity
import dev.mycroblog.core.data.store.ThreadEntryEntity
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.ReaderContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What stays of the lists when the store is cut while the app runs. */
class SessionPruneTest {
    private val database = inMemoryStore()
    private val dao = database.timelines()
    private val context = ReaderContext("https://example.social", "me")

    @After
    fun close() = database.close()

    private fun ids(count: Int) = (0 until count).map { "%04d".format(it) }

    /** A feed read in pages of [page], each of which ends with the cursor "after" its last entry. */
    private suspend fun feed(name: String, count: Int, page: Int = 40, readAt: Long = 0) {
        var rows = emptyList<SocialEntity>()
        for (ids in ids(count).chunked(page)) {
            rows = rows + ids.map { SocialEntity(context.key, name, 0, it) }
            val head = SocialEntity(context.key, name, -1, "", cursor = "after ${ids.last()}", loadedAt = readAt)
            dao.writeSocial(head, rows, emptyList(), emptyList())
            rows = dao.social(context.key, name).drop(1)
        }
    }

    private suspend fun entries(name: String) = dao.social(context.key, name).drop(1).map { it.id }
    private suspend fun cursor(name: String) = dao.social(context.key, name).firstOrNull()?.cursor

    @Test
    fun aFeedIsCutWhereItCanGoOn() = runBlocking {
        feed("list", 400)
        dao.prune(100, 10)
        assertEquals(ids(80), entries("list"))
        assertEquals("after 0079", cursor("list"))
    }

    @Test
    fun aFeedStaysDownToItsReader() = runBlocking {
        feed("list", 400)
        val reader = dao.open.open(context, "list")
        dao.prune(100, 10)
        assertEquals("nobody knows where its reader is", 400, entries("list").size)
        reader.place = listOf("header", "0150", "0155")
        dao.prune(100, 10)
        assertEquals(ids(240), entries("list"))
        assertEquals("after 0239", cursor("list"))
        // Pages longer than what is kept below the reader.
        feed("long", 900, page = 300)
        dao.open.open(context, "long").place = listOf("0310")
        dao.prune(100, 10)
        assertEquals(ids(600), entries("long"))
        // Another screen holds the same feed further up.
        dao.open.open(context, "list").place = listOf("0001")
        dao.prune(100, 10)
        assertEquals(ids(240), entries("list"))
        reader.close()
        dao.prune(100, 10)
        assertEquals(ids(80), entries("list"))
    }

    @Test
    fun openFeedsAndThreadsAreNotDroppedForNewerOnes() = runBlocking {
        for (n in 0 until 4) {
            feed("feed$n", 2, readAt = n.toLong())
            val entry = ThreadEntryEntity(context.key, "thread$n", 0, "post$n", "FOCUS", 0)
            val thread = ThreadEntity(context.key, "thread$n", n.toLong())
            dao.writeThread(listOf(post("post$n")), emptyList(), thread, listOf(entry), n.toLong())
        }
        val open = listOf("feed0", OpenLists.thread("thread0")).map { dao.open.open(context, it) }
        dao.prune(100, 2)
        assertEquals(listOf(2, 0, 2, 2), (0 until 4).map { entries("feed$it").size })
        assertEquals(listOf(1, 0, 1, 1), (0 until 4).map { dao.threadEntries(context.key, "thread$it").size })
        assertTrue(dao.hasPost(context.key, "post0"))
        open.forEach { it.close() }
        dao.prune(100, 2)
        assertEquals(0, entries("feed0").size)
        assertFalse(dao.hasPost(context.key, "post0"))
    }

    private fun post(id: String) = PostEntity(context.key, id, "author", null, "{}")

    private suspend fun timeline(name: String, count: Int) = dao.refreshTimeline(
        context.key,
        name,
        PageEntity(ids(count).map(::post), emptyList(), ids(count), "older"),
        emptySet(),
        false,
        emptySet(),
        1,
    )

    @Test
    fun aTimelineStaysDownToItsReader() = runBlocking {
        for (name in listOf("home", "local")) timeline(name, 500)
        dao.updatePosition(context.key, "home", "0150", 0)
        dao.prune(100, 10)
        assertEquals(ids(151 + READER_MARGIN), dao.ids(context.key, "home"))
        assertEquals(ids(100), dao.ids(context.key, "local"))
        assertEquals(null, dao.timeline(context.key, "local")?.nextCursor)
        // The reader is further down than the place saved last.
        timeline("local", 500)
        dao.open.open(context, "local").place = listOf("0300", "0301")
        dao.updatePosition(context.key, "local", "0002", 0)
        dao.prune(100, 10)
        assertEquals(ids(302 + READER_MARGIN), dao.ids(context.key, "local"))
        assertTrue(dao.timeline(context.key, "local")?.trimmed == true)
    }

    private fun notification(number: Int) =
        NotificationEntity(context.key, "%04d".format(number), "follow", number.toLong(), true, null, null, null, null)

    @Test
    fun notificationsAreCutWhereTheyCanGoOnAndStayDownToTheirReader() = runBlocking {
        // The higher the number, the newer.
        val pages = (399 downTo 0).map(::notification).chunked(40)
        val first = NotificationStateEntity(context.key, true, "0")
        dao.refreshNotifications(first, null, pages[0], emptyList(), emptyList(), emptySet(), emptySet(), 1)
        for ((index, page) in pages.withIndex().drop(1)) {
            dao.addNotifications(context.key, page, emptyList(), emptyList(), 1, "${index - 1}", "$index")
        }
        val reader = dao.open.open(context, NOTIFICATIONS)
        dao.prune(100, 10)
        assertEquals(400, dao.notifications(context.key).size)
        reader.place = listOf("0250")
        dao.prune(100, 10)
        assertEquals(240, dao.notifications(context.key).size)
        assertEquals("5", dao.notificationState(context.key)?.nextCursor)
        reader.place = listOf("0399")
        dao.prune(100, 10)
        assertEquals(80, dao.notifications(context.key).size)
        assertEquals("1", dao.notificationState(context.key)?.nextCursor)
    }

    /** A post of the stream that waits for the list to catch up is in no list yet. */
    @Test
    fun whatWaitsForACatchUpIsKept() = runBlocking {
        timeline("home", 5)
        dao.journal.hold(context.key, "home")
        dao.applyStatus(context.key, "home", listOf(post("waiting")), emptyList(), prepend = true)
        dao.prune(100, 10)
        assertTrue(dao.hasPost(context.key, "waiting"))
    }
}

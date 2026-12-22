package dev.mycroblog.core.data

import dev.mycroblog.core.model.PostCounts
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [TimelineRepository] reads a timeline and its reading position from the store, with no network (ADR-0008 §1–§3): a
 * relaunch shows the same posts and position before my answers.
 */
class TimelineRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val my = FakeMy()
    private val database = inMemoryStore()
    private val opened = mutableListOf<ReaderPreferences>()
    private val address = ServerAddress.parse("example.social")!!
    private val context = ReaderContext(address.origin)

    @After
    fun close() {
        runBlocking { opened.forEach { it.close() } }
        database.close()
    }

    private suspend fun readLocal(): List<String> {
        val preferences = ReaderPreferences(folder.newFolder()).also { opened += it }
        val launch = Launch(my.engine, database, preferences)
        launch.readers.choose(address)
        my.post("local", 7)
        launch.sync.refresh(context, PublicTimeline.LOCAL)
        return launch.timelines.posts(context, PublicTimeline.LOCAL).first().map { it.id }
    }

    @Test
    fun theStoredTimelineIsReadWithNoNetwork() = runBlocking {
        val stored = readLocal()
        assertTrue(stored.isNotEmpty())
        val relaunched = TimelineRepository(database)

        assertEquals(stored, relaunched.posts(context, PublicTimeline.LOCAL).first().map { it.id })
        assertTrue(relaunched.state(context, PublicTimeline.LOCAL).first().loaded)
    }

    @Test
    fun theReadingPositionIsRememberedPerTimeline() = runBlocking {
        val stored = readLocal()
        val position = TimelinePosition(anchorId = stored[2], offset = -48)
        TimelineRepository(database).savePosition(context, PublicTimeline.LOCAL, position)

        val relaunched = TimelineRepository(database)

        assertEquals(position, relaunched.position(context, PublicTimeline.LOCAL))
        assertNull(relaunched.position(context, PublicTimeline.FEDERATED))
    }

    @Test
    fun theReadingPositionIsKeyedByTheServer() = runBlocking {
        val stored = readLocal()
        TimelineRepository(database).savePosition(context, PublicTimeline.LOCAL, TimelinePosition(stored[0], 0))

        assertNull(TimelineRepository(database).position(ReaderContext("https://other.example"), PublicTimeline.LOCAL))
        assertEquals(
            emptyList<String>(),
            TimelineRepository(database).posts(ReaderContext("https://other.example"), PublicTimeline.LOCAL).first(),
        )
    }

    @Test
    fun aClearedPositionIsNone() = runBlocking {
        val stored = readLocal()
        val repository = TimelineRepository(database)
        repository.savePosition(context, PublicTimeline.LOCAL, TimelinePosition(stored[1], 3))
        repository.savePosition(context, PublicTimeline.LOCAL, null)

        assertNull(repository.position(context, PublicTimeline.LOCAL))
    }

    @Test
    fun aChangeOfOnePostLeavesTheOthersAsTheyWereAndSaysOnceWhatABurstCameTo() = runBlocking {
        readLocal()
        val repository = TimelineRepository(database)
        val dao = database.timelines()
        val told = Collections.synchronizedList(mutableListOf<List<TimelinePost>>())
        val reading = launch(Dispatchers.Default) {
            repository.posts(context, PublicTimeline.LOCAL).collect { told += it }
        }
        withTimeout(10_000) { while (told.isEmpty()) delay(10) }
        val before = told.single()
        repeat(50) { count ->
            val changed = before[1].post.copy(counts = PostCounts(count, 0, 0))
            dao.upsertPosts(listOf(changed.toEntity(context)))
        }
        withTimeout(10_000) { while (told.last()[1].post.counts.replies != 49) delay(10) }
        assertTrue("50 changes were told as ${told.size}", told.size < 20)
        val after = told.last()
        for (index in before.indices.filter { it != 1 }) {
            assertEquals(before[index], after[index])
            assertSame(before[index].post, after[index].post)
        }
        // What is written of another timeline changes nothing here.
        val size = told.size
        dao.upsertPosts(listOf(before[0].post.copy(id = "elsewhere").toEntity(context)))
        delay(500)
        assertEquals(size, told.size)
        reading.cancelAndJoin()
    }
}

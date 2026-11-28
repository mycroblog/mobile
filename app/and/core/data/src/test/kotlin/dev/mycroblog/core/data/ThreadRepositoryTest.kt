package dev.mycroblog.core.data

import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.StoredThread
import dev.mycroblog.core.model.ThreadLoad
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [ThreadRepository] reads a post and its thread from the store, with no network: before its thread is loaded, the
 * post the timeline stored alone; once loaded, the thread in its order, also after a relaunch.
 */
class ThreadRepositoryTest {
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
        my.post("local", 3)
        launch.sync.refresh(context, PublicTimeline.LOCAL)
        block()
    }

    @After
    fun close() {
        runBlocking { if (::preferences.isInitialized) preferences.close() }
        database.close()
    }

    private val post get() = my.timelines.getValue("local")[1]

    private suspend fun timelinePost(n: Int) =
        launch.timelines.posts(context, PublicTimeline.LOCAL).first().single { it.id == FakeMy.id(n) }

    @Test
    fun beforeALoadTheThreadIsTheStoredPostAlone() = test {
        my.reply(post)
        val repository = ThreadRepository(database)

        assertEquals(timelinePost(post), repository.post(context, FakeMy.id(post)).first())
        assertEquals(
            StoredThread(posts = listOf(ThreadPost(timelinePost(post), ThreadRole.FOCUS, 0)), loaded = false),
            repository.thread(context, FakeMy.id(post)).first(),
        )
    }

    @Test
    fun afterALoadTheThreadIsReadWithNoNetwork() = test {
        val reply = my.reply(post)
        val nested = my.reply(reply)
        assertEquals(ThreadLoad.Loaded, launch.threadSync.refresh(context, FakeMy.id(reply)))
        val loaded = launch.threads.thread(context, FakeMy.id(reply)).first()

        val relaunched = ThreadRepository(database)
        val thread = relaunched.thread(context, FakeMy.id(reply)).first()

        assertEquals(loaded, thread)
        assertEquals(true, thread.loaded)
        assertEquals(
            listOf(
                Triple(FakeMy.id(post), ThreadRole.ANCESTOR, 0),
                Triple(FakeMy.id(reply), ThreadRole.FOCUS, 0),
                Triple(FakeMy.id(nested), ThreadRole.DESCENDANT, 1),
            ),
            thread.posts.map { Triple(it.id, it.role, it.depth) },
        )
        assertEquals(
            "a reply the thread stored is not read as a post",
            FakeMy.id(nested),
            relaunched.post(context, FakeMy.id(nested)).first()?.id,
        )
    }

    @Test
    fun thePostIsKeyedByTheServer() = test {
        val other = ReaderContext("https://other.example")
        assertNull(ThreadRepository(database).post(other, FakeMy.id(post)).first())
        assertEquals(
            emptyList<ThreadPost>(),
            ThreadRepository(database).thread(other, FakeMy.id(post)).first().posts,
        )
    }
}

package dev.mycroblog.core.data

import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ThreadLoad
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A reader who has not signed in opens a post with replies of the local my's Local timeline (task my:up) and reads its
 * thread with the engine of the app: the post, its ancestors and its descendants in my's order, as the records the
 * timeline shows.
 */
class ThreadIntegrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = OkHttp.create()
    private val database = inMemoryStore()
    private lateinit var preferences: ReaderPreferences
    private lateinit var launch: Launch

    @After
    fun close() {
        runBlocking { if (::preferences.isInitialized) preferences.close() }
        database.close()
        engine.close()
    }

    private suspend fun read(path: String): JsonObject = HttpClient(OkHttp).use { client ->
        Json.parseToJsonElement(client.get("${LocalMy.url}$path").bodyAsText()).jsonObject
    }

    private fun JsonObject.id(): String = getValue("id").jsonPrimitive.content

    @Test
    fun aPostWithRepliesOpensItsThread() = runBlocking {
        val address = ServerAddress.parse(LocalMy.url)
        assertNotNull("\"${LocalMy.url}\" is not a valid server address", address)
        preferences = ReaderPreferences(folder.newFolder())
        launch = Launch(engine, database, preferences)
        launch.readers.choose(address!!)
        val context = launch.readers.reader.first()!!.context
        assertEquals(TimelineLoad.Loaded, launch.sync.refresh(context, PublicTimeline.LOCAL))

        val post = read("/api/v1/timelines/local?limit=40").getValue("items").jsonArray.map { it.jsonObject }
            .firstOrNull { it.getValue("replies_count").jsonPrimitive.int > 0 }
        assertNotNull("the Local timeline of the local my has no post with replies", post)
        val id = post!!.id()
        val timelinePost = launch.timelines.posts(context, PublicTimeline.LOCAL).first().single { it.id == id }
        val thread = read("/api/v1/statuses/$id/context")
        val ancestors = thread.getValue("ancestors").jsonArray.map { it.jsonObject.id() }
        val descendants = thread.getValue("descendants").jsonArray.map { it.jsonObject.id() }
        assertTrue("post $id counts replies but its context has no descendant", descendants.isNotEmpty())

        assertEquals(ThreadLoad.Loaded, launch.threadSync.refresh(context, id))

        val stored = launch.threads.thread(context, id).first()
        assertTrue("the thread of post $id does not say it is loaded", stored.loaded)
        assertEquals(
            "the thread of post $id is not in my's order",
            ancestors + id + descendants,
            stored.posts.map {
                it.id
            },
        )
        assertEquals(
            ancestors.map { ThreadRole.ANCESTOR } + ThreadRole.FOCUS + descendants.map { ThreadRole.DESCENDANT },
            stored.posts.map { it.role },
        )
        assertTrue(
            "a reply of post $id is not deeper than it",
            stored.posts.filter {
                it.role == ThreadRole.DESCENDANT
            }.all {
                it.depth >=
                    1
            },
        )
        assertEquals(
            "the thread does not show the post the timeline shows",
            timelinePost,
            stored.posts.single { it.role == ThreadRole.FOCUS }.post,
        )
    }
}

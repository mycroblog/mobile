package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SocialRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = inMemoryStore()
    private val account = SignedInAccount("https://example.social", FakeMy.id(20), "alice", "Alice")
    private val context = account.context
    private val cursor = FakeMy.cursorAfter(2)
    private val query = "山 +?é/&=:"
    private var serverFailed = false
    private var newest = listOf(3, 2)
    private var next = true
    private val conversation = FakeMy.id(21)
    private var unread = true
    private lateinit var preferences: ReaderPreferences
    private lateinit var repository: SocialRepository
    private val engine = MockEngine { request ->
        assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
        if (serverFailed) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        val body = when (path) {
            "statuses/search" -> {
                assertEquals(query, FakeMy.queryValue(request, "q"))
                val older = FakeMy.queryValue(request, "cursor")
                if (older != null) assertEquals(cursor, older)
                val rows = if (older != null) listOf(2, 1) else newest
                val after = if (older == null && next) ""","next_cursor":"$cursor"""" else ""
                """{"items":[${rows.joinToString { FakeMy.status(it).toString() }}]$after}"""
            }

            "accounts/search" -> {
                assertEquals(query, FakeMy.queryValue(request, "q"))
                """{"items":[${FakeMy.status(3).getValue("account")}]}"""
            }

            "tags/search" -> {
                assertEquals(query, FakeMy.queryValue(request, "q"))
                """{"items":[{"name":"topic","statuses_count":8}]}"""
            }

            "bookmarks", "favourites" -> {
                val item =
                    JsonObject(
                        FakeMy.status(
                            2,
                        ) + mapOf("bookmarked" to JsonPrimitive(true), "favourited" to JsonPrimitive(true)),
                    )
                """{"items":[$item]}"""
            }

            "conversations", "conversations/$conversation/read" -> {
                if (path.endsWith("/read")) unread = false
                val status = JsonObject(FakeMy.status(1) + ("visibility" to JsonPrimitive("direct")))
                val actor = status.getValue("account")
                val message = """{"id":"$conversation","accounts":[$actor],"last_status":$status,"unread":$unread}"""
                if (unread) """{"items":[$message]}""" else message
            }

            "conversations/$conversation/hide" -> return@MockEngine respond("", HttpStatusCode.NoContent)

            else -> error(path)
        }
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }

    @Before
    fun open() = runBlocking<Unit> {
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit { it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(account)) }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val accounts = AccountRepository(
            engine,
            preferences.store,
            vault,
            OAuthClient(engine, OAuthConfig.Default),
            database,
            ReaderRepository(engine, preferences.store),
            CountingRevocations(),
        )
        repository = SocialRepository(engine, database, accounts)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    @Test
    fun searchUsesTheOriginalQueryAndKeepsAccountAndTagResultsSeparate() = runBlocking {
        val people = SocialFeed(SocialKind.ACCOUNTS, "@$query")
        val tags = SocialFeed(SocialKind.TAGS, "#$query")
        assertEquals(TimelineLoad.Loaded, repository.load(context, people))
        assertEquals(TimelineLoad.Loaded, repository.load(context, tags))
        database.timelines().prune(50, 10)
        assertEquals(1, repository.observe(context, people).first().accounts.size)
        assertEquals("topic", repository.observe(context, tags).first().tags.single().name)
        assertFalse(repository.observe(context.copy(accountId = "other"), people).first().loaded)
        database.timelines().deleteContext(context.key)
        assertFalse(repository.observe(context, tags).first().loaded)
    }

    @Test
    fun paginationMergesOverlapAndACompleteRefreshDropsDeletedTail() = runBlocking {
        val feed = SocialFeed(SocialKind.POSTS, query)
        suspend fun ids() = repository.observe(context, feed).first().posts.map { it.id }
        assertEquals(TimelineLoad.Loaded, repository.load(context, feed))
        assertEquals(TimelineLoad.Loaded, repository.load(context, feed, true))
        assertEquals(listOf(3, 2, 1).map(FakeMy::id), ids())
        newest = listOf(4, 3)
        repository.load(context, feed)
        assertEquals(listOf(4, 3, 2, 1).map(FakeMy::id), ids())
        serverFailed = true
        assertTrue(repository.load(context, feed) is TimelineLoad.Failed)
        assertEquals(4, ids().size)
        serverFailed = false
        next = false
        repository.load(context, feed)
        assertEquals(listOf(4, 3).map(FakeMy::id), ids())
    }

    @Test
    fun aCanonicalUpdateImmediatelyRemovesAnUndoneBookmarkAndDeletionRemovesTheFavourite() = runBlocking {
        val saved = SocialFeed(SocialKind.BOOKMARKS)
        val liked = SocialFeed(SocialKind.FAVOURITES)
        repository.load(context, saved)
        repository.load(context, liked)
        val post = repository.observe(context, saved).first().posts.single().post
        database.timelines().upsertPosts(listOf(post.copy(bookmarked = false).toEntity(context)))
        assertTrue(repository.observe(context, saved).first().posts.isEmpty())
        assertEquals(1, repository.observe(context, liked).first().posts.size)
        database.timelines().removePost(context.key, post.id)
        assertTrue(repository.observe(context, liked).first().posts.isEmpty())
    }

    @Test
    fun readingAndHidingAConversationLeavesTheDirectPostInItsThread() = runBlocking {
        val feed = SocialFeed(SocialKind.MESSAGES)
        val messages = repository.observe(context, feed)
        assertEquals(TimelineLoad.Loaded, repository.load(context, feed))
        assertTrue(messages.first().messages.single().unread)
        assertEquals(TimelineLoad.Loaded, repository.conversation(context, conversation, false))
        assertFalse(messages.first().messages.single().unread)
        assertEquals(TimelineLoad.Loaded, repository.conversation(context, conversation, true))
        assertTrue(messages.first().messages.isEmpty())
        assertEquals(FakeMy.id(1), ThreadRepository(database).post(context, FakeMy.id(1)).first()?.id)
    }
}

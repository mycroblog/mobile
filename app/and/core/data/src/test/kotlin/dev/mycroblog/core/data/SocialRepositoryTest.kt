package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.ThreadEntity
import dev.mycroblog.core.data.store.ThreadEntryEntity
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.ThreadRole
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
import org.junit.Assert.assertNull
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
    private val followed = mutableListOf<String?>()
    private val conversation = FakeMy.id(21)
    private var unread = true
    private lateinit var preferences: ReaderPreferences
    private lateinit var repository: SocialRepository
    private val engine = MockEngine { request ->
        assertEquals("Bearer access", request.headers[HttpHeaders.Authorization])
        if (serverFailed) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        val historical = """{"id":"$conversation","title":"Past","content":"<p>Test</p>",
            "published_at":"2025-01-01T00:00:00Z","revised_at":"2025-01-02T00:00:00Z",
            "read":false,"ended":true,"ends_at":"2025-01-03T00:00:00Z"}"""
        val body = when (path) {
            "announcements/history" -> """{"items":[$historical]}"""

            "announcements/$conversation" -> historical

            "tags/local" -> """{"name":"Local","following":true,"url":"https://example.social/tags/Local"}"""

            "lists", "accounts/$conversation/lists" -> {
                val first = """{"id":"${FakeMy.id(
                    12,
                )}","name":"A","members_count":1,"created_at":"2025-01-03T00:00:00Z"}"""
                val second = first.replace(FakeMy.id(12), FakeMy.id(13))
                if (path == "lists") """{"items":[$first,$second]}""" else """{"items":[$first]}"""
            }

            "accounts/relationships" -> {
                val id = checkNotNull(FakeMy.queryValue(request, "id"))
                """{"items":[{"id":"$id","following":true,"show_boosts":false}]}"""
            }

            "timelines/list/$conversation" ->
                """{"items":[${FakeMy.status(1)}],"next_cursor":"$cursor"}"""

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
                followed += FakeMy.queryValue(request, "following")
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
    fun listMembershipAndTagInformationAreScopedToTheTarget() = runBlocking {
        val memberships = SocialFeed(SocialKind.LISTS, conversation)
        assertEquals(TimelineLoad.Loaded, repository.load(context, memberships))
        val tools = repository.observe(context, memberships).first().tools
        assertEquals(listOf(true, false), tools.map { (it.details as CommunityDetails.NamedList).member })
        assertFalse(repository.observe(context, SocialFeed(SocialKind.LISTS)).first().loaded)
        val tag = SocialFeed(SocialKind.FOLLOWED_TAGS, "local")
        assertEquals(TimelineLoad.Loaded, repository.load(context, tag))
        val info = repository.observe(context, tag).first().tools.single().details as CommunityDetails.Hashtag
        assertTrue(info.following)
        assertEquals("https://example.social/tags/Local", info.url)
    }

    @Test
    fun historyAndDetailPreserveTheEndedAnnouncement() = runBlocking {
        val history = SocialFeed(SocialKind.ANNOUNCEMENTS, "history")
        val detail = SocialFeed(SocialKind.ANNOUNCEMENTS, conversation)
        for (feed in listOf(history, detail)) {
            assertEquals(TimelineLoad.Loaded, repository.load(context, feed))
            val item = repository.observe(context, feed).first().tools.single()
            val announcement = item.details as CommunityDetails.Announcement
            assertEquals(conversation, item.id)
            assertTrue(announcement.ended)
            assertFalse(announcement.read)
            assertTrue(checkNotNull(announcement.endsAt) > announcement.published)
        }
    }

    @Test
    fun accountSearchLoadsFollowPreferences() = runBlocking {
        val people = SocialFeed(SocialKind.SEARCH_ACCOUNTS, query)
        assertEquals(TimelineLoad.Loaded, repository.load(context, people))
        val page = repository.observe(context, people).first()
        val relation = page.relationships.getValue(page.accounts.single().id)
        assertTrue(relation.following)
        assertFalse(relation.showBoosts)
    }

    @Test
    fun aSearchAmongTheFollowedIsOneOfItsOwn() = runBlocking {
        val all = SocialFeed(SocialKind.SEARCH_ACCOUNTS, query)
        val some = all.copy(followed = true)
        assertEquals(TimelineLoad.Loaded, repository.load(context, some))
        assertEquals(1, repository.observe(context, some).first().accounts.size)
        assertFalse(repository.observe(context, all).first().loaded)
        assertEquals(TimelineLoad.Loaded, repository.load(context, all))
        assertEquals(listOf("true", null), followed)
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
    fun accountEventsUpdateOnlyTheirOwnFeedAndPreservePagination() = runBlocking {
        fun parse(kind: String, data: String): StreamEvent {
            val parser = StreamParser()
            parser.line("\uFEFFevent: $kind")
            parser.line("data: $data")
            return checkNotNull(parser.line(""))
        }
        val feed = SocialFeed(SocialKind.MESSAGES)
        assertEquals(TimelineLoad.Loaded, repository.load(context, feed))
        val status = JsonObject(FakeMy.status(1) + ("visibility" to JsonPrimitive("direct")))
        val receipt = """{"id":"$conversation","accounts":[],"last_status":$status,"unread":false}"""
        repository.applyEvent(context, feed, parse("conversation", receipt))
        assertFalse(repository.observe(context, feed).first().messages.single().unread)

        val list = SocialFeed(SocialKind.LIST_POSTS, conversation)
        assertEquals(TimelineLoad.Loaded, repository.load(context, list))
        fun update(id: String) = parse("list_update", """{"list_id":"$id","status":${FakeMy.status(2)}}""")
        repository.applyEvent(context, list, update(FakeMy.id(13)))
        assertEquals(1, repository.observe(context, list).first().posts.size)
        repeat(2) { repository.applyEvent(context, list, update(conversation)) }
        val page = repository.observe(context, list).first()
        assertEquals(listOf(FakeMy.id(2), FakeMy.id(1)), page.posts.map { it.id })
        assertEquals(cursor, database.timelines().social(context.key, list.key).first().cursor)
    }

    @Test
    fun aMessageThatArrivesJoinsTheOpenConversationOnce() = runBlocking {
        val messages = SocialFeed(SocialKind.MESSAGES)
        val threads = ThreadRepository(database)
        suspend fun shown() = threads.thread(context, FakeMy.id(1)).first().posts.map { it.id }
        fun message(n: Int, parent: Int) = StreamEvent(
            "conversation",
            """{"id":"$conversation","accounts":[],"unread":true,"last_status":${JsonObject(
                FakeMy.status(n) + ("in_reply_to_id" to JsonPrimitive(FakeMy.id(parent))),
            )}}""",
        )
        val first = ApiJson.decodeFromString<Status>(FakeMy.status(1).toString()).toRecords()
        database.timelines().writeThread(
            first.posts.map { it.toEntity(context) },
            first.accounts.map { it.toEntity(context) },
            ThreadEntity(context.key, FakeMy.id(1), 0),
            listOf(ThreadEntryEntity(context.key, FakeMy.id(1), 0, FakeMy.id(1), ThreadRole.FOCUS.name, 0)),
            asked = 0,
        )
        // The list of conversations was not read.
        repeat(2) { repository.applyEvent(context, messages, message(2, parent = 1)) }
        assertEquals(listOf(1, 2).map(FakeMy::id), shown())
        repository.applyEvent(context, messages, message(4, parent = 3))
        assertEquals(listOf(1, 2).map(FakeMy::id), shown())
        assertNull(threads.post(context, FakeMy.id(4)).first())
        assertFalse(repository.observe(context, messages).first().loaded)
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

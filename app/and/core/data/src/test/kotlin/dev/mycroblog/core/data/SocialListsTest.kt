package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.RefusalDraft
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The lists that a person manages, their profile and their conversations, as the store keeps them. */
class SocialListsTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = inMemoryStore()
    private val account = SignedInAccount("https://example.social", FakeMy.id(20), "alice", "Alice")
    private val context = account.context
    private val cursor = FakeMy.cursorAfter(2)
    private val blocks = SocialFeed(SocialKind.BLOCKS)
    private val profile = SocialFeed(SocialKind.ACCOUNT, FakeMy.id(20))
    private var blocked = listOf(1, 2, 3, 4)
    private var failing = emptySet<String>()
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var slow: CompletableDeferred<Unit>? = null
    private val asked = mutableListOf<List<String>>()
    private var answered = Int.MAX_VALUE
    private lateinit var preferences: ReaderPreferences
    private lateinit var repository: SocialRepository
    private lateinit var moderation: ModerationRepository
    private val requests = Collections.synchronizedList(mutableListOf<String>())

    private fun person(n: Int) = JsonObject(
        FakeMy.status(1).getValue("account").jsonObject + mapOf(
            "id" to JsonPrimitive(FakeMy.id(n)),
            "acct" to JsonPrimitive("person$n"),
            "display_name" to JsonPrimitive("Person $n"),
        ),
    )

    private fun conversation(n: Int, unread: Boolean) = """{"id":"${FakeMy.id(n)}","unread":$unread,
        "accounts":[${person(30)},${person(31)}],
        "last_status":${JsonObject(FakeMy.status(n) + ("visibility" to JsonPrimitive("direct")))}}"""

    private fun own(name: String) = JsonObject(
        person(20) + storeJson().parseToJsonElement(
            """{"display_name":"$name","discoverable":true,"indexable":true,"ai_opt_out":false,"feed_enabled":true,
            "feed_follows_indexable":true,"follows_visibility":"public","attribution_domains":[],
            "source":{"note":"New bio","fields":[],"privacy":"public","sensitive":false,"language":"en"},
            "posting":{"visibility_ceiling":"public","visibilities":["public"]},
            "statuses_count":3,"follow_requests_count":0,"permissions":[]}""",
        ).jsonObject,
    )

    private val engine = MockEngine { request ->
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        requests += path
        held[path]?.await()
        if (path in failing) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
        val body = when {
            path == "blocks" -> {
                val older = FakeMy.queryValue(request, "cursor") != null
                val page = if (older) blocked.drop(2) else blocked.take(2)
                val next = if (older) "" else ""","next_cursor":"$cursor""""
                """{"items":[${page.joinToString { person(it).toString() }}]$next}"""
            }

            path.endsWith("/block") && request.method == HttpMethod.Delete -> {
                val id = path.split('/')[1]
                blocked = blocked.filterNot { FakeMy.id(it) == id }
                """{"id":"$id","blocking":false}"""
            }

            path == "lists" && request.method == HttpMethod.Post ->
                """{"id":"${FakeMy.id(9)}","name":"New","members_count":0,"created_at":"2026-01-01T00:00:00Z"}"""

            path == "statuses/search" -> {
                slow?.await()
                """{"items":[${FakeMy.status(3)}]}"""
            }

            path == "instance" -> FakeMy.instanceFixture()

            path == "accounts/update_credentials" || path == "accounts/verify_credentials" ->
                own(if (path.startsWith("accounts/update")) "New name" else "Alice").toString()

            path == "accounts/${FakeMy.id(20)}" -> person(20).toString()

            path == "accounts/${FakeMy.id(20)}/statuses" -> """{"items":[${FakeMy.status(1)}]}"""

            path == "accounts/${FakeMy.id(21)}" -> person(21).toString()

            path == "accounts/${FakeMy.id(21)}/statuses" -> """{"items":[${FakeMy.status(1)}]}"""

            path == "accounts/relationships" -> {
                val ids = request.url.parameters.names().flatMap { request.url.parameters.getAll(it).orEmpty() }
                asked += ids
                if (ids.size > 1 && asked.size > answered) {
                    return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
                }
                ids.joinToString(prefix = """{"items":[""", postfix = "]}") {
                    val number = it.takeLast(3).toInt(radix = 16)
                    """{"id":"$it","following":${number % 3 == 0},"requested":${number % 3 == 2}}"""
                }
            }

            path == "events" -> """{"items":[]}"""

            path == "conversations" -> """{"items":[${conversation(5, true)},${conversation(4, false)}]}"""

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
        val readers = ReaderRepository(engine, preferences.store)
        val oauth = OAuthClient(engine, OAuthConfig.Default)
        val accounts =
            AccountRepository(engine, preferences.store, vault, oauth, database, readers, CountingRevocations())
        repository = SocialRepository(engine, database, accounts)
        moderation = ModerationRepository(engine, accounts, database)
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    private suspend fun blockedIds() = repository.observe(context, blocks).first().tools.map { it.id }

    @Test
    fun anUnblockedAccountOfAnOlderPageLeavesTheListAndTheOthersStay() = runBlocking {
        repository.load(context, blocks)
        repository.load(context, blocks, older = true)
        assertEquals(listOf(1, 2, 3, 4).map(FakeMy::id), blockedIds())
        val change = CommunityAction.Restore(FakeMy.id(4))
        assertEquals(TimelineLoad.Loaded, repository.manage(context, blocks, change, "key"))
        assertEquals(listOf(1, 2, 3).map(FakeMy::id), blockedIds())
        // Another device took the third one off the list; a refresh does not keep it from the pages read before.
        blocked = listOf(1, 2)
        repository.load(context, blocks)
        assertEquals(listOf(1, 2).map(FakeMy::id), blockedIds())
    }

    @Test
    fun whoIsFollowedIsKnownOnlyAsFarAsTheServerTold() = runBlocking {
        val ids = (1..50).map(FakeMy::id)
        val all = repository.followed(context, ids)
        assertEquals(listOf(ids.take(40), ids.drop(40)), asked)
        assertNull(all.failure)
        assertEquals(ids.toSet(), all.known.keys)
        assertEquals(listOf(false, true, true), listOf(1, 2, 3).map { all.known[FakeMy.id(it)] })
        asked.clear()
        answered = 1
        val some = repository.followed(context, ids)
        assertTrue(some.failure != null)
        assertEquals(ids.take(40).toSet(), some.known.keys)
    }

    @Test
    fun aSlowRequestKeepsNoOtherListWaiting() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        slow = gate
        val search = SocialFeed(SocialKind.POSTS, "slow")
        val waiting = async { repository.load(context, search) }
        withTimeout(10_000) {
            while ("statuses/search" !in requests) yield()
            assertEquals(TimelineLoad.Loaded, repository.load(context, blocks))
        }
        assertFalse(waiting.isCompleted)
        gate.complete(Unit)
        assertEquals(TimelineLoad.Loaded, waiting.await())
        assertEquals(1, repository.observe(context, search).first().posts.size)
    }

    @Test
    fun aChangeThatTheServerTookIsNoFailureWhenTheListCannotBeReadAgain() = runBlocking {
        failing = setOf("accounts/${FakeMy.id(20)}", "blocks")
        val name = CommunityAction.NameList(null, "New")
        assertEquals(TimelineLoad.Loaded, repository.manage(context, SocialFeed(SocialKind.LISTS), name, "key"))
        val draft = ProfileDraft(name = "Alice")
        val saved = repository.updateProfile(context, draft, draft.copy(name = "New name"), null, null)
        assertEquals(TimelineLoad.Loaded, saved)
    }

    @Test
    fun aProfileIsKeptApartFromItsPostsAndShowsTheAnswerToAChange() = runBlocking {
        val posts = SocialFeed(SocialKind.PROFILE, FakeMy.id(20), ProfileScope.MEDIA)
        assertEquals(TimelineLoad.Loaded, repository.load(context, profile))
        failing = setOf("accounts/${FakeMy.id(20)}/statuses")
        assertTrue(repository.load(context, posts) is TimelineLoad.Failed)
        assertEquals("@person20", repository.observe(context, profile).first().profile?.account?.handle)
        assertNull(repository.observe(context, posts).first().profile)
        val before = requests.size
        val draft = checkNotNull(repository.observe(context, profile).first().profile?.editor)
        repository.updateProfile(context, draft, draft.copy(name = "New name"), null, null)
        val shown = checkNotNull(repository.observe(context, profile).first().profile)
        assertEquals("New name", shown.name)
        assertEquals("New bio", shown.source)
        assertEquals(listOf("accounts/update_credentials"), requests.drop(before))
    }

    @Test
    fun aSlowReadOfTheOwnProfileKeepsAnEditMadeMeanwhile() = runBlocking {
        assertEquals(TimelineLoad.Loaded, repository.load(context, profile))
        val draft = checkNotNull(repository.observe(context, profile).first().profile?.editor)
        val path = "accounts/${FakeMy.id(20)}"
        held[path] = CompletableDeferred()
        requests.clear()
        withTimeout(10_000) {
            val reading = async { repository.load(context, profile) }
            while (path !in requests) yield()
            repository.updateProfile(context, draft, draft.copy(name = "New name"), null, null)
            held.getValue(path).complete(Unit)
            assertEquals(TimelineLoad.Loaded, reading.await())
        }
        val shown = checkNotNull(repository.observe(context, profile).first().profile)
        assertEquals("New name", shown.name)
        assertEquals("New name", shown.editor?.name)
    }

    @Test
    fun noPartOfAProfileWaitsForAnother() = runBlocking {
        val id = FakeMy.id(21)
        val other = SocialFeed(SocialKind.ACCOUNT, id)
        val posts = SocialFeed(SocialKind.PROFILE, id)
        suspend fun shown() = repository.observe(context, other).first()
        for (path in listOf("accounts/$id", "accounts/relationships", "events")) held[path] = CompletableDeferred()
        assertNull(shown().profile)
        // The author of a post is known before the server tells of them.
        val author = Account(id, listOf(TextRun("Author")), "@author", null, emptyList(), null)
        database.timelines().upsertAccounts(listOf(author.toEntity(context)))
        assertEquals("@author", shown().profile?.account?.handle)
        assertFalse(shown().loaded)
        withTimeout(10_000) {
            val reading = async { repository.load(context, other) }
            while (!requests.containsAll(held.keys)) yield()
            assertEquals(TimelineLoad.Loaded, repository.load(context, posts))
            held.getValue("accounts/$id").complete(Unit)
            repository.observe(context, other).first { it.loaded && it.profile?.account?.handle == "@person21" }
            assertNull(shown().profile?.relation)
            held.getValue("accounts/relationships").complete(Unit)
            repository.observe(context, other).first { it.profile?.relation?.following == true }
            assertFalse(reading.isCompleted)
            failing = setOf("events")
            held.getValue("events").complete(Unit)
            assertEquals(TimelineLoad.Loaded, reading.await())
        }
        // The relation cannot be read: what is known of the person stays, and the screen can try again.
        failing = setOf("accounts/relationships")
        assertTrue(repository.load(context, other) is TimelineLoad.Failed)
        assertTrue(shown().profile?.relation?.following == true)
    }

    @Test
    fun aConversationNamesItsPeopleAndTheUnreadOnesAreCounted() = runBlocking {
        val feed = SocialFeed(SocialKind.MESSAGES)
        assertEquals(0, repository.unreadConversations(context).first())
        repository.load(context, feed)
        database.timelines().prune(50, 10)
        val messages = repository.observe(context, feed).first().messages
        assertEquals(listOf("@person30", "@person31"), messages.first().participants.map { it.handle })
        assertEquals(1, repository.unreadConversations(context).first())
        val receipt = StreamEvent("conversation", conversation(5, false))
        repository.applyEvent(context, feed, receipt)
        assertEquals(0, repository.unreadConversations(context).first())
    }

    @Test
    fun aFailedLookOfTheOptionsKeepsTheLastKnownOnes() = runBlocking {
        failing = setOf("instance")
        val unknown = repository.searchOptions(context)
        assertNull(unknown.options)
        assertTrue(unknown.failure != null)
        failing = emptySet()
        val known = checkNotNull(repository.searchOptions(context).options)
        failing = setOf("instance")
        assertEquals(known, repository.searchOptions(context).options)
    }

    @Test
    fun handlingARequestLowersTheirTotals() = runBlocking {
        val requested = SocialFeed(SocialKind.NOTIFICATION_REQUESTS)
        val rows = listOf(
            entity(requested, -1, "", null),
            entity(requested, 0, REQUEST_SUMMARY, CommunityDetails.RequestSummary(2, 7)),
            entity(requested, 1, FakeMy.id(7), CommunityDetails.NotificationRequest(3, null)),
        )
        database.timelines().setSocial(rows)
        assertEquals(
            TimelineLoad.Loaded,
            repositoryAccepting().manage(context, requested, CommunityAction.Decide(FakeMy.id(7), true), "key"),
        )
        val left = repository.observe(context, requested).first().tools
        assertEquals(CommunityDetails.RequestSummary(1, 4), left.single().details)
    }

    private fun entity(feed: SocialFeed, position: Int, id: String, details: CommunityDetails?) =
        dev.mycroblog.core.data.store.SocialEntity(
            context.key,
            feed.key,
            position,
            id,
            metadata = details?.let { storeJson().encodeToString<CommunityDetails>(it) },
        )

    private fun repositoryAccepting(): SocialRepository {
        val accepting = MockEngine { respond("", HttpStatusCode.NoContent) }
        val vault = MemoryVault().also { runBlocking { it.write(context.key, Tokens("a", "r", Long.MAX_VALUE)) } }
        val readers = ReaderRepository(accepting, preferences.store)
        val oauth = OAuthClient(accepting, OAuthConfig.Default)
        val accounts =
            AccountRepository(accepting, preferences.store, vault, oauth, database, readers, CountingRevocations())
        return SocialRepository(accepting, database, accounts)
    }

    @Test
    fun anAppealWaitsInTheStoreOfItsAccountUntilItIsSent() = runBlocking {
        val draft = RefusalDraft("decision", "A long post. ".repeat(8_000), "Please look again")
        moderation.keepRefusalDraft(context, draft)
        assertEquals(draft, moderation.refusalDraft(context))
        assertNull(moderation.refusalDraft(context.copy(accountId = FakeMy.id(21))))
        moderation.keepRefusalDraft(context, null)
        assertNull(moderation.refusalDraft(context))
    }
}

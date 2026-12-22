package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.data.store.RelationshipEntity
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

/** What a block, a mute or a muted server hides of the store, and that it hides it only for as long as it lasts. */
class ExclusionsTest {
    @get:Rule val folder = TemporaryFolder()

    private val me = person(100, "me")
    private val bob = person(101, "bob@sub.remote.example")
    private val carol = person(102, "carol")
    private val dave = person(103, "dave@notremote.example")

    private val account = SignedInAccount("https://my.example", FakeMy.id(100), "me", "Me")
    private val context = account.context
    private val bobId = FakeMy.id(101)

    /** What the server holds, by the name of the entry, newest first. */
    private val entries: Map<String, JsonObject> = run {
        val bobs = post(20, bob)
        val carols = post(19, carol)
        val quote = JsonObject(mapOf("state" to JsonPrimitive("accepted"), "quoted_status" to post(1, bob)))
        linkedMapOf(
            "bobs" to bobs,
            "carols" to carols,
            "boost of bob" to post(18, carol, "boost" to bobs),
            "boost by bob" to post(17, bob, "boost" to carols),
            "quoting" to post(16, carol, "quote" to quote),
            "own boost" to post(15, me, "boost" to bobs),
            "tagged" to post(14, bob, "followed_tags" to JsonArray(listOf(JsonPrimitive("cats")))),
            // The name of this server only ends like the muted one.
            "alike" to post(13, dave),
        )
    }
    private val all = entries.keys.toList()
    private val names = entries.entries.associate { (name, post) -> text(post, "id") to name }

    /** The entries that the server leaves out, as for a block or a mute of its own. */
    private var omitted = emptySet<String>()
    private var relationship = """"following":false"""
    private var mutes = ""
    private var mutedServers = ""

    private val engine = MockEngine { request ->
        val listed = entries.filterKeys { it !in omitted }.values
        val body = when (val path = request.url.encodedPath.removePrefix("/api/v1/")) {
            "timelines/home", "timelines/federated", "timelines/list/$LIST", "timelines/tag/cats",
            "accounts/$bobId/statuses", "bookmarks",
            -> items(listed)

            "notifications" -> items(listed.map(::notification))

            "accounts/search" -> items(listOf(bob))

            "accounts/$bobId" -> bob.toString()

            "notifications/marker" -> """{"unread_count":5}"""

            "accounts/relationships" -> """{"items":[{"id":"$bobId",$relationship}]}"""

            "mutes" -> """{"items":[$mutes]}"""

            "domain_mutes" -> """{"items":[$mutedServers]}"""

            else -> if (path.startsWith("accounts/$bobId/")) {
                """{"id":"$bobId",$relationship}"""
            } else {
                return@MockEngine respond("", HttpStatusCode.NotFound)
            }
        }
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private val database = inMemoryStore()
    private val dao = database.timelines()
    private val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
    private lateinit var preferences: ReaderPreferences
    private lateinit var sync: TimelineSync
    private lateinit var notifications: NotificationRepository
    private lateinit var social: SocialRepository
    private lateinit var actions: SocialActionRepository
    private val timelines = TimelineRepository(database)
    private val feeds = listOf(
        SocialFeed(SocialKind.LIST_POSTS, LIST),
        SocialFeed(SocialKind.HASHTAG, "cats"),
        SocialFeed(SocialKind.PROFILE, bobId, scope = ProfileScope.MEDIA),
    )

    private fun person(n: Int, acct: String) = JsonObject(
        FakeMy.status(1).getValue("account").jsonObject +
            mapOf("id" to JsonPrimitive(FakeMy.id(n)), "acct" to JsonPrimitive(acct)),
    )

    private fun post(n: Int, author: JsonObject, vararg fields: Pair<String, JsonElement>) =
        JsonObject(FakeMy.status(n) + ("account" to author) + fields)

    private fun text(value: JsonObject, name: String) = (value.getValue(name) as JsonPrimitive).content

    private fun items(values: Collection<JsonObject>) =
        JsonObject(mapOf("items" to JsonArray(values.toList()))).toString()

    /** A notification of whom [post] comes from. */
    private fun notification(post: JsonObject) = JsonObject(
        post.filterKeys { it in setOf("id", "created_at", "account") } +
            mapOf("type" to JsonPrimitive("follow"), "read" to JsonPrimitive(false)),
    )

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
        val scheduler = object : PostScheduler {
            override suspend fun schedule(context: String, id: String) = Unit

            override suspend fun cancel(context: String) = Unit
        }
        sync = TimelineSync(engine, database, readers, accounts)
        notifications = NotificationRepository(engine, database, accounts, sync)
        social = SocialRepository(engine, database, accounts)
        val storage = OutboxStorage(queue, folder.newFolder(), scheduler) { error("No media") }
        actions = SocialActionRepository(engine, accounts, database, storage, social::relationship)
        for (timeline in listOf(HomeTimeline, PublicTimeline.FEDERATED)) {
            assertEquals(TimelineLoad.Loaded, sync.refresh(context, timeline))
        }
        assertEquals(TimelineLoad.Loaded, notifications.refresh(context))
        for (feed in feeds) assertEquals(TimelineLoad.Loaded, social.load(context, feed))
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        queue.close()
        database.close()
        engine.close()
    }

    private suspend fun posts(timeline: Timeline): List<TimelinePost> = timelines.posts(context, timeline).first()

    private suspend fun shown(timeline: Timeline) = posts(timeline).map { names[it.id] }

    private suspend fun shown(feed: SocialFeed) = social.observe(context, feed).first().posts.map { names[it.id] }

    private suspend fun notified() = notifications.items(context).first().map { names[it.id] }

    private suspend fun quote() = posts(HomeTimeline).first { names[it.id] == "quoting" }.post.quote

    private suspend fun save(
        blocking: Boolean = false,
        muting: Boolean = false,
        hides: Boolean? = null,
        until: Long? = null,
    ) = dao.saveRelationships(
        listOf(RelationshipEntity(context.key, bobId, blocking, muting, hides, until, System.currentTimeMillis())),
    )

    /** Everything is there as it was read. */
    private suspend fun assertUntouched() {
        assertEquals(all, shown(HomeTimeline))
        assertEquals(all, shown(PublicTimeline.FEDERATED))
        assertEquals(all, notified())
        for (feed in feeds) assertEquals(all, shown(feed))
        assertEquals("accepted", quote()?.state)
        assertEquals(FakeMy.id(1), quote()?.id)
    }

    @Test
    fun aFollowAndWhatItShowsHideAndChangeNothing() = runBlocking {
        assertUntouched()
        val before = posts(HomeTimeline)
        relationship = """"following":true"""
        val feed = SocialFeed(SocialKind.ACCOUNT, bobId)
        for (action in listOf(CommunityAction.ShowBoosts(bobId, false), CommunityAction.Subscribe(bobId, true))) {
            assertEquals(TimelineLoad.Loaded, social.manage(context, feed, action, UUID.randomUUID().toString()))
        }
        for (kind in listOf(ActionKind.FOLLOW, ActionKind.UNFOLLOW)) {
            actions.act(context, SocialAction(kind, bobId))
            assertTrue(actions.send(actions.pending(context).first().single().id))
        }
        assertUntouched()
        assertEquals(before, posts(HomeTimeline))
    }

    @Test
    fun aBlockFromThePostIsStoredAndHidesUntilItIsUndone() = runBlocking {
        relationship = """"blocking":true"""
        assertEquals(TimelineLoad.Loaded, actions.act(context, SocialAction(ActionKind.BLOCK, bobId)))
        assertTrue(checkNotNull(dao.relationshipWith(context.key, bobId)).blocking)
        assertHidden("blocked_account")
        assertNull(quote()?.id)

        relationship = """"blocking":false"""
        assertEquals(TimelineLoad.Loaded, actions.act(context, SocialAction(ActionKind.UNBLOCK, bobId)))
        assertUntouched()
    }

    @Test
    fun aMuteFromThePostIsStoredWithItsSettingsAndHidesUntilItIsUndone() = runBlocking {
        relationship = """"muting":true"""
        assertEquals(TimelineLoad.Loaded, actions.act(context, SocialAction(ActionKind.MUTE, bobId, muteSeconds = 60)))
        val stored = checkNotNull(dao.relationshipWith(context.key, bobId))
        assertEquals(true, stored.hidesNotifications)
        assertTrue(checkNotNull(stored.mutedUntil) in System.currentTimeMillis()..System.currentTimeMillis() + 60_000)
        assertHidden("muted_account")
        assertEquals(FakeMy.id(1), quote()?.id)
        assertEquals(5, notifications.state(context).first().unreadCount)

        relationship = """"muting":false"""
        val list = SocialFeed(SocialKind.MUTES)
        val restored = social.manage(context, list, CommunityAction.Restore(bobId), UUID.randomUUID().toString())
        assertEquals(TimelineLoad.Loaded, restored)
        assertUntouched()
    }

    private suspend fun assertHidden(quoteState: String) {
        assertEquals(LEFT, shown(HomeTimeline))
        assertEquals(LEFT, shown(PublicTimeline.FEDERATED))
        assertEquals(LEFT, shown(feeds[0]))
        assertEquals(LEFT, shown(feeds[1]))
        assertEquals(listOf("carols", "boost of bob", "quoting", "own boost", "alike"), notified())
        assertEquals(quoteState, quote()?.state)
        // The profile was opened on purpose: it shows what the server answered.
        assertEquals(all, shown(feeds[2]))
    }

    @Test
    fun aMuteThatKeepsTheNotificationsHidesNone() = runBlocking {
        save(muting = true, hides = false)
        assertEquals(LEFT, shown(HomeTimeline))
        assertEquals(all, notified())
    }

    @Test
    fun whatIsUnknownHidesNothing() = runBlocking {
        save(muting = true)
        assertUntouched()
        // The answer to another change tells no settings of a known mute, which stay.
        save(muting = true, hides = false)
        save(muting = true)
        assertEquals(LEFT, shown(HomeTimeline))
        assertEquals(all, notified())
    }

    @Test
    fun aMutedServerHidesWhatTheServerLeavesOut() = runBlocking {
        dao.setMutedServer(mutedServer(context, "remote.example"))
        // Home keeps the posts of whom the reader follows there, and what the reader boosted.
        val followed = all - listOf("boost of bob", "tagged")
        assertEquals(followed, shown(HomeTimeline))
        assertEquals(followed, shown(feeds[0]))
        val open = followed - "bobs"
        assertEquals(open, shown(PublicTimeline.FEDERATED))
        assertEquals(open, shown(feeds[1]))
        assertEquals(all, shown(feeds[2]))
        assertEquals(listOf("carols", "boost of bob", "quoting", "own boost", "alike"), notified())
        assertEquals("blocked_domain", quote()?.state)

        dao.forgetMutedServer(context.key, "remote.example", Long.MAX_VALUE)
        assertUntouched()
    }

    @Test
    fun aTimedMuteEndsByItself() = runBlocking {
        save(muting = true, hides = true, until = System.currentTimeMillis() + 1_000)
        val seen = withTimeout(20_000) {
            timelines.posts(context, HomeTimeline).takeWhile { it.size < all.size }.toList()
        }
        assertEquals(LEFT, seen.last().map { names[it.id] })
        assertUntouched()
    }

    @Test
    fun aRefreshMeanwhileKeepsWhatIsHidden() = runBlocking {
        save(muting = true, hides = true)
        omitted = all.toSet() - LEFT.toSet()
        assertEquals(TimelineLoad.Loaded, sync.refresh(context, HomeTimeline))
        assertEquals(LEFT, shown(HomeTimeline))
        for (feed in feeds.take(2)) assertEquals(TimelineLoad.Loaded, social.load(context, feed))
        omitted = setOf("bobs", "boost by bob", "tagged")
        assertEquals(TimelineLoad.Loaded, notifications.refresh(context))
        save()
        assertUntouched()
    }

    @Test
    fun aPersonIsNoLongerShownAsMutedAfterATimedMute() = runBlocking {
        relationship = """"muting":true"""
        val feed = SocialFeed(SocialKind.SEARCH_ACCOUNTS, "bob")
        assertEquals(TimelineLoad.Loaded, social.load(context, feed))
        suspend fun isMuted() = social.observe(context, feed).first().relationships.getValue(bobId).muting
        save(muting = true, hides = true, until = System.currentTimeMillis() + 60_000)
        assertTrue(isMuted())
        save(muting = true, hides = true, until = System.currentTimeMillis() - 1)
        assertFalse(isMuted())
    }

    @Test
    fun aProfileNoLongerSaysMutedAfterATimedMute() = runBlocking {
        relationship = """"muting":true"""
        val feed = SocialFeed(SocialKind.ACCOUNT, bobId)
        assertEquals(TimelineLoad.Loaded, social.load(context, feed))
        suspend fun isMuted() = social.observe(context, feed).first().profile?.relation?.muting
        save(muting = true, hides = true, until = System.currentTimeMillis() + 60_000)
        assertEquals(true, isMuted())
        save(muting = true, hides = true, until = System.currentTimeMillis() - 1)
        assertEquals(false, isMuted())
    }

    @Test
    fun aRefreshDropsWhatTheServerNoLongerHas() = runBlocking {
        omitted = setOf("bobs")
        sync.refresh(context, HomeTimeline)
        notifications.refresh(context)
        assertEquals(all - "bobs", shown(HomeTimeline))
        assertEquals(all - "bobs", notified())
    }

    @Test
    fun whatChangedOnAnotherDeviceIsReadAgainOnAConnection() = runBlocking {
        save(muting = true, hides = true)
        dao.setMutedServer(mutedServer(context, "remote.example"))
        relationship = """"muting":true"""
        mutes = """{"account":$bob,"hide_notifications":false}"""
        mutedServers = """{"domain":"remote.example","created_at":"2026-01-01T00:00:00Z"}"""
        sync.refreshExclusions(context)
        assertEquals(false, dao.relationshipWith(context.key, bobId)?.hidesNotifications)
        assertEquals(1, dao.mutedServers(context.key).first().size)

        relationship = """"muting":false"""
        mutes = ""
        mutedServers = ""
        sync.refreshExclusions(context)
        assertUntouched()
    }

    @Test
    fun anAnswerDoesNotOverwriteWhatWasWrittenAfterItsQuestion() = runBlocking {
        val now = System.currentTimeMillis()
        save(blocking = true)
        dao.saveRelationships(
            listOf(RelationshipEntity(context.key, bobId, false, false, null, null, now)),
            now - 10_000,
        )
        assertEquals(LEFT, shown(HomeTimeline))
    }

    @Test
    fun pruningKeepsWhatHidesAndSigningOutForgetsIt() = runBlocking {
        save(blocking = true)
        dao.setMutedServer(mutedServer(context, "remote.example"))
        val others = (1..3).map {
            RelationshipEntity(context.key, FakeMy.id(it), false, false, null, null, Long.MAX_VALUE)
        }
        dao.saveRelationships(others)
        dao.prune(1, 10)
        assertEquals(1, dao.relationships(context.key).first().count { it.blocking })
        assertEquals(2, dao.relationships(context.key).first().size)
        assertEquals(1, dao.mutedServers(context.key).first().size)
        dao.deleteContext(context.key)
        assertTrue(dao.relationships(context.key).first().isEmpty())
        assertTrue(dao.mutedServers(context.key).first().isEmpty())
    }

    @Test
    fun aNewFilterStillTakesTheQuotesAway() = runBlocking {
        dao.expireQuotes(context.key, null)
        assertNull(quote()?.id)
    }

    private companion object {
        val LIST = FakeMy.id(200)

        /** The entries without the posts of bob, his boosts and the boosts of his posts. */
        val LEFT = listOf("carols", "quoting", "alike")
    }
}

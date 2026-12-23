package dev.mycroblog.core.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.data.store.SocialEntity
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** No request holds back a write, and no late answer takes the place of one. */
class StoreOrderTest {
    @get:Rule val folder = TemporaryFolder()

    private val account = SignedInAccount("https://my.example", FakeMy.id(100), "me", "Me")
    private val context = account.context
    private val chats = SocialFeed(SocialKind.MESSAGES)

    /** What the server has, newest first. It answers with what it has when it is asked. */
    @Volatile private var home = listOf(2, 1)

    @Volatile private var local = listOf(1)

    @Volatile private var notices = emptyList<Int>()

    @Volatile private var heldBack = 1

    @Volatile private var moreChats: String? = null

    @Volatile private var moreNotices: String? = null

    @Volatile private var conversations = emptyList<JsonObject>()

    @Volatile private var saved = mapOf(3 to "Three", 2 to "Two", 1 to "One")

    @Volatile private var scheduled = emptySet<Int>()

    /** The requests that wait until the test lets them go, and those that arrived. */
    private val held = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val arrived = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val refused = ConcurrentHashMap<String, HttpStatusCode>()
    private val asked = ConcurrentLinkedQueue<String>()
    private val events = ByteChannel()

    private val engine = MockEngine { request ->
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        val name = if (FakeMy.queryValue(request, "cursor") == null) path else "$path older"
        val body = when (path) {
            "streaming" -> return@MockEngine respond(
                events,
                headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
            )

            "timelines/home" -> page(home, FakeMy.queryValue(request, "cursor"))

            "timelines/local" -> page(local, null)

            "notifications" -> items(notices.map(::notice), moreNotices)

            "notifications/marker" -> """{"unread_count":${notices.size}}"""

            "conversations" -> items(conversations, moreChats)

            "notifications/requests/summary" -> """{"notifications_count":$heldBack,"accounts_count":1}"""

            "accounts/relationships" ->
                items(request.url.parameters.getAll("id").orEmpty().map { relation(it, following = false) })

            "events", "follow_requests", "interaction_requests" -> items(emptyList())

            "drafts" -> items(saved.keys.map(::draft))

            "accounts/search" -> items(listOf(2, 1).map { JsonObject(author + ("id" to JsonPrimitive(FakeMy.id(it)))) })

            else -> when {
                path.startsWith("drafts/") -> {
                    val n = saved.keys.first { FakeMy.id(it) in path }
                    if (path.endsWith("/schedule")) scheduled += n
                    val body = draft(n).toString()
                    if (request.method == HttpMethod.Delete) saved -= n
                    if (request.method == HttpMethod.Delete) "" else body
                }

                path.endsWith("/follow") -> relation(path.split('/')[1], following = true).toString()

                path.endsWith("/context") -> """{"ancestors":[],"descendants":[]}"""

                path.endsWith("/favourite") -> post(2, liked = true).toString()

                path.startsWith("statuses/") -> post((1..99).first { FakeMy.id(it) in path }).toString()

                path.endsWith("/read") && path.startsWith("conversations") -> conversations.first().toString()

                else -> ""
            }
        }
        asked += name
        arrived.getOrPut(name) { CompletableDeferred() }.complete(Unit)
        held[name]?.await()
        refused.remove(name)?.let { return@MockEngine respond("", it) }
        if (body.isEmpty()) return@MockEngine respond("", HttpStatusCode.NoContent)
        val type = HttpHeaders.ContentType to listOf("application/json")
        respond(body, headers = headersOf(type, HttpHeaders.ETag to listOf("v2")))
    }

    private val database = inMemoryStore()
    private val dao = database.timelines()
    private val timelines = TimelineRepository(database)
    private lateinit var preferences: ReaderPreferences
    private lateinit var accounts: AccountRepository
    private lateinit var sync: TimelineSync
    private lateinit var threads: ThreadSync
    private lateinit var notifications: NotificationRepository
    private lateinit var social: SocialRepository
    private lateinit var calendar: EventRepository
    private lateinit var drafts: DraftRepository
    private lateinit var actions: SocialActionRepository
    private val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
    private val author = FakeMy.status(1).getValue("account").jsonObject

    private fun items(values: List<JsonElement>, next: String? = null) = JsonObject(
        mapOf("items" to JsonArray(values)) + listOfNotNull(next?.let { "next_cursor" to JsonPrimitive(it) }),
    ).toString()

    private fun page(posts: List<Int>, cursor: String?): String {
        val start = cursor?.toInt() ?: 0
        val end = start + 3
        val next = if (end < posts.size) mapOf("next_cursor" to JsonPrimitive("$end")) else emptyMap()
        return JsonObject(mapOf("items" to JsonArray(posts.drop(start).take(3).map { post(it) })) + next).toString()
    }

    private fun post(n: Int, liked: Boolean = false, parent: Int? = null) = JsonObject(
        FakeMy.status(n) + mapOf("favourited" to JsonPrimitive(liked)) +
            (parent?.let { mapOf("in_reply_to_id" to JsonPrimitive(FakeMy.id(it))) } ?: emptyMap()),
    )

    private fun draft(n: Int) = JsonObject(
        FakeMy.status(n).filterKeys { it in setOf("id", "created_at") } +
            mapOf(
                "updated_at" to JsonPrimitive("2026-12-01T00:00:00Z"),
                "text" to JsonPrimitive(saved.getValue(n)),
                "spoiler_text" to JsonPrimitive(""),
                "sensitive" to JsonPrimitive(false),
                "visibility" to JsonPrimitive("public"),
                "media" to JsonArray(emptyList()),
            ) + if (n in scheduled) mapOf("scheduled_at" to JsonPrimitive("2027-01-01T00:00:00Z")) else emptyMap(),
    )

    private fun relation(id: String, following: Boolean) =
        JsonObject(mapOf("id" to JsonPrimitive(id), "following" to JsonPrimitive(following)))

    private fun notice(n: Int) = JsonObject(
        FakeMy.status(n).filterKeys { it in setOf("id", "created_at", "account") } +
            mapOf("type" to JsonPrimitive("follow"), "read" to JsonPrimitive(false)),
    )

    private fun chat(n: Int, message: Int) = JsonObject(
        mapOf(
            "id" to JsonPrimitive(FakeMy.id(n)),
            "accounts" to JsonArray(emptyList()),
            "last_status" to post(message),
            "unread" to JsonPrimitive(true),
        ),
    )

    @Before
    fun open() = runBlocking<Unit> {
        preferences = ReaderPreferences(folder.newFolder())
        preferences.store.edit { it[stringPreferencesKey("accounts")] = storeJson().encodeToString(listOf(account)) }
        val vault = MemoryVault()
        vault.write(context.key, Tokens("access", "refresh", Long.MAX_VALUE))
        val readers = ReaderRepository(engine, preferences.store)
        val oauth = OAuthClient(engine, OAuthConfig.Default)
        accounts =
            AccountRepository(engine, preferences.store, vault, oauth, database, readers, CountingRevocations())
        accounts.deviceLocale = { Locale.JAPAN }
        sync = TimelineSync(engine, database, readers, accounts)
        threads = ThreadSync(engine, database, accounts)
        notifications = NotificationRepository(engine, database, accounts, sync)
        social = SocialRepository(engine, database, accounts)
        calendar = EventRepository(engine, database, accounts)
        val scheduler = object : PostScheduler {
            override suspend fun schedule(context: String, id: String) = Unit
        }
        val storage = OutboxStorage(queue, folder.newFolder(), scheduler)
        drafts = DraftRepository(engine, accounts, storage, database, sync)
        actions = SocialActionRepository(engine, accounts, database, storage, social::relationship)
        assertEquals(TimelineLoad.Loaded, sync.refresh(context, HomeTimeline))
    }

    @After
    fun close() {
        held.values.forEach { it.complete(Unit) }
        runBlocking { preferences.close() }
        queue.close()
        database.close()
        engine.close()
    }

    @Test
    fun aWriteThatBeganEndsWithoutWhoAskedForIt() = test {
        for (repository in listOf(accounts, null)) {
            val began = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            var ended = false
            val screen = launch {
                repository.writeForContext(context) {
                    began.complete(Unit)
                    released.await()
                    ended = true
                }
            }
            began.await()
            screen.cancel()
            released.complete(Unit)
            screen.join()
            assertTrue(ended)
        }
    }

    private fun ids(vararg numbers: Int) = numbers.map(FakeMy::id)

    private suspend fun shown(timeline: Timeline = HomeTimeline) =
        timelines.posts(context, timeline).first().map { it.id }

    private suspend fun isLiked(n: Int) =
        timelines.posts(context, HomeTimeline).first().single { it.id == FakeMy.id(n) }.post.favourited

    private suspend fun apply(kind: String, data: Any, timeline: Timeline = HomeTimeline) =
        sync.applyEvent(context, timeline, StreamEvent(kind, data.toString()))

    private suspend fun delete(n: Int) = apply("delete", """{"id":"${FakeMy.id(n)}"}""")

    private fun hold(request: String) {
        arrived.remove(request)
        held[request] = CompletableDeferred()
    }

    private fun release(request: String) {
        held.remove(request)?.complete(Unit)
    }

    private suspend fun waitFor(request: String) = arrived.getOrPut(request) { CompletableDeferred() }.await()

    /** Runs [body] while [load] waits for the answer to [request], then lets that answer be written. */
    private fun during(request: String, load: suspend () -> TimelineLoad, body: suspend () -> Unit) = test {
        hold(request)
        val loading = launch { assertEquals(TimelineLoad.Loaded, load()) }
        waitFor(request)
        body()
        release(request)
        loading.join()
    }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) {
        withTimeout(30_000) { body() }
    }

    private suspend fun eventually(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    private fun duringHomeRefresh(body: suspend () -> Unit) =
        during("timelines/home", { sync.refresh(context, HomeTimeline) }, body)

    private suspend fun shownDrafts() = drafts.observe(context).first().rows

    @Test
    fun aSlowRefreshOfTheDraftsHoldsBackNoChangeAndUndoesNone() {
        test { drafts.refresh(context) }
        val load = suspend {
            drafts.refresh(context)
            TimelineLoad.Loaded
        }
        during("drafts", load) {
            drafts.act(context, FakeMy.id(3), DraftAction.Delete, "delete")
            drafts.act(context, FakeMy.id(2), DraftAction.Schedule(1), "schedule")
            assertEquals(ids(2, 1), shownDrafts().map { it.id })
            assertNotNull(shownDrafts().first().scheduled)
        }
        test {
            assertEquals(ids(2, 1), shownDrafts().map { it.id })
            assertNotNull(shownDrafts().first().scheduled)
        }
    }

    @Test
    fun aSlowRefreshOfTheDraftsKeepsAnEdit() {
        test { drafts.refresh(context) }
        val load = suspend {
            drafts.refresh(context)
            TimelineLoad.Loaded
        }
        during("drafts", load) {
            saved = saved + (1 to "Edited")
            val draft = PostDraft("Edited", serverDraftId = FakeMy.id(1), serverVersion = "v")
            assertEquals("v2", drafts.save(context, draft, null, "save").draft.serverVersion)
            assertEquals("Edited", shownDrafts().last().draft.text)
        }
        test { assertEquals("Edited", shownDrafts().last().draft.text) }
    }

    @Test
    fun aSlowSearchForAccountsShowsAFollowMadeMeanwhile() {
        val people = SocialFeed(SocialKind.SEARCH_ACCOUNTS, "someone")
        during("accounts/relationships", { social.load(context, people) }) {
            actions.act(context, SocialAction(ActionKind.FOLLOW, FakeMy.id(1)))
            assertTrue(actions.send(actions.pending(context).first().single().id))
        }
        test {
            val known = social.observe(context, people).first().relationships
            assertEquals(mapOf(FakeMy.id(2) to false, FakeMy.id(1) to true), known.mapValues { it.value.following })
        }
    }

    @Test
    fun anActionWaitsOnlyForOneOnTheSameAccount() = test {
        val slow = "accounts/${FakeMy.id(1)}/follow"
        hold(slow)
        actions.act(context, SocialAction(ActionKind.FOLLOW, FakeMy.id(1)))
        val first = actions.pending(context).first().single().id
        val sending = launch { assertTrue(actions.send(first)) }
        waitFor(slow)
        actions.act(context, SocialAction(ActionKind.FOLLOW, FakeMy.id(2)))
        assertTrue(actions.send(actions.pending(context).first().single { it.id != first }.id))
        actions.act(context, SocialAction(ActionKind.FOLLOW, FakeMy.id(1)))
        val next = actions.pending(context).first().single().id
        val waiting = launch { assertTrue(actions.send(next)) }
        delay(100)
        assertEquals(1, asked.count { it == slow })
        release(slow)
        joinAll(sending, waiting)
        assertEquals(2, asked.count { it == slow })
    }

    @Test
    fun nothingWaitsForASlowRefresh() {
        notices = listOf(9)
        duringHomeRefresh {
            dao.updatePosition(context.key, HomeTimeline.apiName, FakeMy.id(1), 0)
            assertEquals(TimelineLoad.Loaded, sync.refresh(context, PublicTimeline.LOCAL))
            assertEquals(ids(1), shown(PublicTimeline.LOCAL))
            threads.refresh(context, FakeMy.id(2))
            assertEquals(TimelineLoad.Loaded, notifications.refresh(context))
            assertEquals(TimelineLoad.Loaded, social.load(context, chats))
            apply("update", post(3))
            assertEquals(ids(3, 2, 1), shown())
        }
        assertEquals(FakeMy.id(1), runBlocking { dao.timeline(context.key, HomeTimeline.apiName)?.anchorId })
    }

    @Test
    fun aSlowRefreshKeepsWhatWasDoneMeanwhile() {
        home = listOf(3, 2, 1)
        duringHomeRefresh {
            apply("status_update", post(2, liked = true))
            delete(1)
            apply("update", post(4))
        }
        test {
            assertEquals(ids(4, 3, 2), shown())
            assertTrue(isLiked(2))
        }
    }

    @Test
    fun aPostDeletedBeforeItsPageArrivesStaysDeleted() {
        home = listOf(3, 2, 1)
        duringHomeRefresh { delete(3) }
        test {
            assertEquals(ids(2, 1), shown())
            assertFalse(dao.hasPost(context.key, FakeMy.id(3)))
        }
    }

    @Test
    fun aThreadKeepsTheNewerPostAndTheReplyThatCame() {
        test { threads.refresh(context, FakeMy.id(2)) }
        val request = "statuses/${FakeMy.id(2)}/context"
        val load = suspend { threads.refresh(context, FakeMy.id(2)).let { TimelineLoad.Loaded } }
        during(request, load) {
            apply("status_update", post(2, liked = true))
            val reply = post(5, parent = 2)
            val records = storeRecords(reply)
            dao.addReply(context.key, FakeMy.id(2), records.first, records.second)
        }
        test {
            assertEquals(ids(2, 5), dao.threadEntries(context.key, FakeMy.id(2)).map { it.postId })
            assertTrue(isLiked(2))
        }
        during(request, load) { delete(2) }
        test { assertTrue(dao.threadEntries(context.key, FakeMy.id(2)).isEmpty()) }
    }

    private fun storeRecords(status: JsonObject) = ApiJson
        .decodeFromString(Status.serializer(), status.toString()).toRecords()
        .let { records -> records.posts.map { it.toEntity(context) } to records.accounts.map { it.toEntity(context) } }

    @Test
    fun anOlderPageDoesNotFollowAListThatWasReplaced() {
        home = (20 downTo 1).toList()
        test { sync.reload(context, HomeTimeline) }
        during("timelines/home older", { sync.loadOlder(context, HomeTimeline) }) {
            home = listOf(50)
            sync.reload(context, HomeTimeline)
        }
        test { assertEquals(ids(50), shown()) }
    }

    @Test
    fun anOlderPageDoesNotFollowAListThatWasCut() {
        home = (20 downTo 1).toList()
        test { sync.reload(context, HomeTimeline) }
        during("timelines/home older", { sync.loadOlder(context, HomeTimeline) }) { dao.prune(2, 10) }
        test { assertEquals(ids(20, 19), shown()) }
    }

    @Test
    fun anOlderPageDoesNotFollowAFeedThatWasCut() {
        conversations = listOf(chat(30, 1), chat(31, 2), chat(32, 3), chat(33, 4))
        moreChats = "more"
        test {
            social.load(context, chats)
            social.load(context, chats)
            val stored = dao.social(context.key, chats.key)
            // As if the first page had ended after the second conversation.
            dao.insertSocial(listOf(stored[2].copy(cursor = "second")))
        }
        during("conversations older", { social.load(context, chats, older = true) }) {
            conversations = listOf(chat(35, 5))
            dao.prune(3, 10)
        }
        test {
            assertEquals(ids(30, 31), dao.social(context.key, chats.key).drop(1).map { it.id })
            assertEquals("second", dao.social(context.key, chats.key).first().cursor)
        }
    }

    @Test
    fun theStoreIsCutAgainAndAgainWhileTheAppIsInFront() = test {
        suspend fun fill(name: String) = dao.writeSocial(
            SocialEntity(context.key, name, -1, "", cursor = "end"),
            List(TimelineSync.MAX_ENTRIES + 100) { SocialEntity(context.key, name, 0, "$it", cursor = "$it") },
            emptyList(),
            emptyList(),
        )

        suspend fun isCut(name: String) = dao.social(context.key, name).size == TimelineSync.MAX_ENTRIES + 1
        fill("first")
        val front = launch { sync.keepPruned(every = 300) }
        eventually { isCut("first") }
        fill("second")
        eventually { isCut("second") }
        front.cancelAndJoin()
        fill("third")
        // Coming to the front again soon does not cut at once, but what is due is not forgotten.
        val again = launch { sync.keepPruned(every = 300) }
        eventually { isCut("third") }
        again.cancelAndJoin()
    }

    @Test
    fun aRefreshBringsBackAFeedThatWasDroppedMeanwhile() {
        conversations = listOf(chat(30, 1), chat(31, 2))
        test { social.load(context, chats) }
        during("conversations", { social.load(context, chats) }) { dao.prune(10, 0) }
        test { assertEquals(ids(30, 31), social.observe(context, chats).first().messages.map { it.id }) }
    }

    @Test
    fun anOlderPageOfNotificationsDoesNotFollowAListThatWasCut() {
        notices = (20 downTo 11).toList()
        moreNotices = "more"
        test {
            notifications.refresh(context)
            dao.upsertNotifications(listOf(dao.notifications(context.key)[4].copy(cursor = "fifth")))
        }
        during("notifications older", { notifications.loadOlder(context) }) {
            notices = listOf(5)
            dao.prune(6, 10)
        }
        test {
            assertEquals((20 downTo 16).map(FakeMy::id), notifications.items(context).first().map { it.id })
            assertEquals("fifth", dao.notificationState(context.key)?.nextCursor)
        }
    }

    @Test
    fun notificationsKeepWhatCameWasReadAndWasDismissed() {
        notices = listOf(8, 7, 6)
        test { notifications.refresh(context) }
        during("notifications", { notifications.refresh(context) }) {
            notifications.applyEvent(context, StreamEvent("notification", notice(9).toString()))
            notifications.markRead(context, ids(8))
            notifications.dismiss(context, ids(7))
        }
        test {
            val items = notifications.items(context).first()
            assertEquals(ids(9, 8, 6), items.map { it.id })
            assertEquals(listOf(false, true, false), items.map { it.read })
        }
    }

    @Test
    fun conversationsKeepWhatCameWasReadAndWasHidden() {
        conversations = listOf(chat(30, 1), chat(31, 2), chat(32, 3))
        test { social.load(context, chats) }
        during("conversations", { social.load(context, chats) }) {
            conversations = listOf(JsonObject(chat(30, 1) + ("unread" to JsonPrimitive(false))))
            assertEquals(TimelineLoad.Loaded, social.conversation(context, FakeMy.id(30), hide = false))
            assertEquals(TimelineLoad.Loaded, social.conversation(context, FakeMy.id(31), hide = true))
            social.applyEvent(context, chats, StreamEvent("conversation", chat(32, 4).toString()))
        }
        test {
            val messages = social.observe(context, chats).first().messages
            assertEquals(ids(32, 30), messages.map { it.id })
            assertEquals(ids(4, 1), messages.map { it.post.id })
            assertEquals(listOf(true, false), messages.map { it.unread })
        }
    }

    @Test
    fun aMessageThatComesDuringTheReadingIsUnread() {
        conversations = listOf(chat(30, 1))
        test { social.load(context, chats) }
        val read = "conversations/${FakeMy.id(30)}/read"
        during(read, { social.conversation(context, FakeMy.id(30), hide = false) }) {
            social.applyEvent(context, chats, StreamEvent("conversation", chat(30, 2).toString()))
        }
        test {
            val message = social.observe(context, chats).first().messages.single()
            assertEquals(FakeMy.id(2), message.post.id)
            assertTrue(message.unread)
        }
    }

    @Test
    fun eventsLoadSideBySide() {
        val feed = EventFeed(EventSection.LIST)
        during("events", { calendar.load(context, feed) }) {
            val board = EventFeed(EventSection.INVITATIONS, FakeMy.id(40))
            withTimeout(5_000) { calendar.load(context, board) }
        }
    }

    /** Post 4 was missed. Until the list is read again, a new post must not pass for the one after the newest known. */
    @Test
    fun eventsDoNotWaitForTheCatchUpNorHideWhatWasMissed() = test {
        home = listOf(5, 4, 3, 2, 1)
        hold("timelines/home")
        val loads = ConcurrentLinkedQueue<TimelineLoad>()
        val following = launch { sync.stream(context, HomeTimeline) { loads += it } }
        waitFor("timelines/home")
        events.writeStringUtf8("event: update\ndata: ${post(6)}\n\n")
        events.writeStringUtf8("event: status_update\ndata: ${post(1, liked = true)}\n\n")
        events.flush()
        eventually { isLiked(1) }
        assertEquals(ids(2, 1), shown())
        release("timelines/home")
        eventually { shown() == ids(6, 5, 4, 3, 2, 1) }
        apply("update", post(7))
        assertEquals(FakeMy.id(7), shown().first())
        following.cancelAndJoin()
    }

    @Test
    fun aCatchUpThatFailedIsTriedAgain() = test {
        home = listOf(3, 2, 1)
        refused["timelines/home"] = HttpStatusCode.ServiceUnavailable
        val loads = ConcurrentLinkedQueue<TimelineLoad>()
        val following = launch { sync.stream(context, HomeTimeline) { loads += it } }
        eventually { shown() == ids(3, 2, 1) }
        assertTrue((loads.first() as TimelineLoad.Failed).failure != TimelineFailure.NotOffered)
        following.cancelAndJoin()
    }

    @Test
    fun aBurstOfNotificationsReadsTheMarkerOnceAndNothingWaitsForIt() = test {
        val following = launch { notifications.stream(context) {} }
        waitFor("notifications/marker")
        eventually { notifications.state(context).first().loaded }
        hold("notifications/marker")
        asked.clear()
        notices = listOf(9, 8, 7)
        for (n in listOf(7, 8, 9)) events.writeStringUtf8("event: notification\ndata: ${notice(n)}\n\n")
        events.flush()
        eventually { notifications.items(context).first().size == 3 }
        waitFor("notifications/marker")
        assertEquals(0, notifications.state(context).first().unreadCount)
        release("notifications/marker")
        eventually { notifications.state(context).first().unreadCount == 3 }
        assertEquals(1, asked.count { it == "notifications/marker" })
        following.cancelAndJoin()
    }

    @Test
    fun whatAnEventSaysOfTheRequestsStays() = test {
        val following = launch { notifications.stream(context) {} }
        eventually { notifications.state(context).first().loaded }
        hold(SUMMARY)
        val loading = launch { notifications.refreshRequests(context) }
        waitFor(SUMMARY)
        val data = """{"notifications_count":5,"accounts_count":2}"""
        events.writeStringUtf8("event: notification_requests\ndata: $data\n\n")
        events.flush()
        eventually { notifications.requests(context).first().held == 5L }
        release(SUMMARY)
        loading.join()
        assertEquals(5L, notifications.requests(context).first().held)
        heldBack = 3
        notifications.refreshRequests(context)
        assertEquals(3L, notifications.requests(context).first().held)
        following.cancelAndJoin()
    }

    private companion object {
        const val SUMMARY = "notifications/requests/summary"
    }
}

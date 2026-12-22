package dev.mycroblog.core.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mycroblog.core.data.auth.OAuthClient
import dev.mycroblog.core.data.auth.OAuthConfig
import dev.mycroblog.core.data.auth.Pkce
import dev.mycroblog.core.data.auth.RefreshResult
import dev.mycroblog.core.data.auth.TokenResult
import dev.mycroblog.core.data.auth.Tokens
import dev.mycroblog.core.data.store.OutboxDatabase
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.Audience
import dev.mycroblog.core.model.AudienceRule
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.Delivery
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftConflict
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.EventReminderSettings
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.EventSettings
import dev.mycroblog.core.model.FilterWord
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.Interaction
import dev.mycroblog.core.model.MediaType
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.NoticeRule
import dev.mycroblog.core.model.NoticeSender
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PreferenceChange
import dev.mycroblog.core.model.ProfileScope
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.RoomView
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignInResult
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.VoiceSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app's sign-in against the local my (task my:up), with the app's OAuth client (the CIMD client of
 * OAuthConfig.Default) and its account repository over an in-memory vault: the code exchange, the refresh, the
 * revocation that ends a sign-in, and the sign-out that leaves nothing of the account (ADR-0007 §4, §6).
 *
 * The browser's part, my's sign-in and consent screens, is done by [HeadlessMy]; everything after the redirect is the
 * app's.
 */
class SignInIntegrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val config = OAuthConfig.Default
    private var offline = false
    private val engine = HeadlessMy.engine { offline }
    private val oauth = OAuthClient(engine, config)
    private val database = inMemoryStore()
    private val vault = MemoryVault()
    private val revocations = CountingRevocations()
    private lateinit var preferences: ReaderPreferences
    private lateinit var readers: ReaderRepository
    private lateinit var accounts: AccountRepository

    /** A second origin of the local my, which the app takes for a second server. */
    private val otherOrigin: String = LocalMy.url.let {
        when {
            "//localhost" in it -> it.replace("//localhost", "//127.0.0.1")
            "//127.0.0.1" in it -> it.replace("//127.0.0.1", "//localhost")
            else -> error("the local my at $it is neither at localhost nor at 127.0.0.1")
        }
    }

    @Before
    fun open() {
        preferences = ReaderPreferences(folder.newFolder())
        readers = ReaderRepository(engine, preferences.store)
        accounts = AccountRepository(engine, preferences.store, vault, oauth, database, readers, revocations)
        accounts.deviceLocale = { Locale.JAPAN }
    }

    @After
    fun close() {
        runBlocking { preferences.close() }
        database.close()
        engine.close()
    }

    /** Signs [person] in through the app's authorize URL and exchanges the code, as the app does after the redirect. */
    private suspend fun tokensOf(person: HeadlessMy.Person): Tokens {
        val pkce = Pkce.generate()
        val state = UUID.randomUUID().toString()
        val callback = person.approve(oauth.authorizeUrl(LocalMy.url, pkce, state))
        assertEquals("the state my sent back", state, callback.parameters["state"])
        val code = callback.parameters["code"] ?: error("no code in $callback")
        val result = oauth.exchangeCode(LocalMy.url, code, pkce.verifier)
        return (result as? TokenResult.Issued)?.tokens ?: error("the code of ${person.username} exchanged for $result")
    }

    private suspend fun add(person: HeadlessMy.Person, origin: String = LocalMy.url): Pair<SignedInAccount, Tokens> {
        val tokens = tokensOf(person)
        return added(origin, tokens) to tokens
    }

    private suspend fun added(origin: String, tokens: Tokens): SignedInAccount {
        val result = accounts.addAccount(origin, tokens)
        return (result as? SignInResult.SignedIn)?.account ?: error("adding the account at $origin answered $result")
    }

    private suspend fun status(accessToken: String, origin: String = LocalMy.url): Int =
        HeadlessMy.verifyCredentials(accessToken, origin).first

    @Test
    fun articlesPollsAndQuotesUseTheSameDurableDeliveryQueue() = runBlocking<Unit> {
        val (host, token) = add(HeadlessMy.layla)
        val reader = host.context
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val repository =
            PostRepository(
                engine,
                accounts,
                TimelineSync(engine, database, readers, accounts),
                ThreadSync(engine, database, accounts),
                storage,
            )
        val home = TimelineRepository(database).posts(reader, HomeTimeline)
        val created = mutableListOf<String>()
        suspend fun send(draft: PostDraft): dev.mycroblog.core.model.PostRecord {
            val key = repository.enqueue(reader, null, draft)
            assertTrue(repository.send(key))
            val pending = repository.observe(reader).first()
            assertTrue(pending.toString(), pending.isEmpty())
            val post = home.first().first().post
            created += post.id
            return post
        }
        try {
            val article = send(PostDraft("## A heading", article = ArticleDraft("A title")))
            assertEquals("A title", article.article?.title)
            val poll = send(PostDraft("Choose one", poll = EventPoll(listOf("Tea", "Coffee"), 3600, false, false)))
            assertEquals(2, poll.poll?.options?.size)
            val source = checkNotNull(ComposerRepository(accounts, engine).target(reader, poll.id, null))
            assertTrue(source.post.canQuote(reader.accountId))
            val quote = send(
                PostDraft(
                    "A quote",
                    quotedStatusId = source.post.id,
                    quoteVisibility = source.post.visibility,
                    quoteRemote = source.author.handle?.drop(1)?.contains('@') != false,
                ),
            )
            assertEquals(poll.id, quote.quotedPostId)
            assertEquals("Choose one", quote.quote?.text)
        } finally {
            for (id in created.asReversed()) HeadlessMy.changePost(token.accessToken, id)
            queue.close()
        }
    }

    @Test
    fun serverDraftsRespectVersionsAndScheduleAndPublishArticles() = runBlocking<Unit> {
        val (host, token) = add(HeadlessMy.layla)
        val reader = host.context
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val drafts =
            DraftRepository(
                engine,
                accounts,
                storage,
                database,
                TimelineSync(engine, database, readers, accounts),
            )
        val posts = PostRepository(
            engine,
            accounts,
            TimelineSync(engine, database, readers, accounts),
            ThreadSync(engine, database, accounts),
            storage,
            drafts,
        )
        fun key() = UUID.randomUUID().toString()
        val title = "Draft " + key().take(7)
        val article =
            PostDraft(
                text = "## Introduction\n\nHello!",
                article = ArticleDraft(title),
                visibility = PostVisibility.UNLISTED,
                language = "en",
            )
        val created = drafts.save(reader, article, null, key())
        var published = false
        try {
            val first = drafts.get(reader, created.id)
            assertTrue(drafts.preview(reader, article).body.any { it.plainText.contains("Introduction") })
            drafts.save(reader, first.draft.copy(text = "Revised"), null, key())
            val stale = runCatching { drafts.save(reader, first.draft, null, key()) }.exceptionOrNull()
            assertTrue(stale is DraftConflict)
            drafts.act(reader, created.id, DraftAction.Schedule(System.currentTimeMillis() + 86400000), key())
            drafts.refresh(reader)
            assertTrue(drafts.observe(reader).first().rows.single { it.id == created.id }.scheduled != null)
            drafts.act(reader, created.id, DraftAction.Schedule(null), key())
            drafts.act(reader, created.id, DraftAction.Publish, key())
            published = true
            val status = TimelineRepository(database).posts(reader, HomeTimeline).first().first {
                it.post.article?.title ==
                    title
            }
            try {
                val source = drafts.source(reader, status.id)
                assertEquals("Revised", source.text)
                val edit = source.copy(text = "Edited")
                assertTrue(posts.send(posts.enqueue(reader, null, edit, delivery = Delivery(DeliveryKind.EDIT))))
                assertEquals("Edited", drafts.source(reader, status.id).text)
            } finally {
                HeadlessMy.changePost(token.accessToken, status.id)
            }
        } finally {
            if (!published) drafts.act(reader, created.id, DraftAction.Delete, key())
            queue.close()
        }
    }

    @Test
    fun profileToolsPersistAcrossRefreshAndAreScopedToTheReader() = runBlocking<Unit> {
        val context = add(HeadlessMy.layla).first.context
        val social = SocialRepository(engine, database, accounts)
        val label = "tools" + UUID.randomUUID().toString().take(7)
        suspend fun read(kind: SocialKind, value: String = ""): SocialPage {
            val feed = SocialFeed(kind, value)
            assertEquals(kind.name, TimelineLoad.Loaded, social.load(context, feed))
            return social.observe(context, feed).first()
        }
        suspend fun act(kind: SocialKind, action: CommunityAction) {
            val result = social.manage(context, SocialFeed(kind), action, UUID.randomUUID().toString())
            assertEquals(action.toString(), TimelineLoad.Loaded, result)
        }
        for (kind in listOf(
            SocialKind.BLOCKS,
            SocialKind.MUTES,
            SocialKind.FOLLOW_REQUESTS,
            SocialKind.REPORTS,
            SocialKind.ANNOUNCEMENTS,
            SocialKind.INTERACTION_REQUESTS,
            SocialKind.NOTIFICATION_REQUESTS,
        )) {
            read(kind)
        }
        val other = read(SocialKind.ACCOUNTS, "ren").accounts.first { it.handle == "@ren" }
        read(SocialKind.FEATURED_TAGS, other.id)
        read(SocialKind.SUGGESTIONS)
        val feed = SocialFeed(SocialKind.PROFILE, other.id)
        suspend fun relationship() = checkNotNull(read(SocialKind.ACCOUNT, other.id).profile?.relation)
        suspend fun change(action: CommunityAction) {
            val result = social.manage(context, feed, action, UUID.randomUUID().toString())
            assertEquals(action.toString(), TimelineLoad.Loaded, result)
        }
        val original = relationship()
        try {
            change(CommunityAction.Note(other.id, label))
            assertEquals(label, relationship().note)
            change(CommunityAction.Subscribe(other.id, !original.subscribed))
            assertEquals(!original.subscribed, relationship().subscribed)
        } finally {
            change(CommunityAction.Note(other.id, original.note))
            change(CommunityAction.Subscribe(other.id, original.subscribed))
        }
        val tags = SocialKind.FOLLOWED_TAGS
        act(tags, CommunityAction.Hashtag(label, true))
        try {
            assertTrue(read(tags).tools.any { it.id == label })
        } finally {
            act(tags, CommunityAction.Hashtag(label, false))
        }
        val lists = SocialKind.LISTS
        act(lists, CommunityAction.NameList(null, label))
        val list = read(lists).tools.single { (it.details as CommunityDetails.NamedList).name == label }
        try {
            act(lists, CommunityAction.NameList(list.id, label + "2"))
            read(SocialKind.LIST_POSTS, list.id)
            read(SocialKind.LIST_ACCOUNTS, list.id)
        } finally {
            act(lists, CommunityAction.DeleteList(list.id))
        }
        val filters = SocialKind.FILTERS
        val filter = CommunityDetails.Filter(label, false, listOf("home"), listOf(FilterWord(label, true)), null)
        act(filters, CommunityAction.SaveFilter(null, filter))
        val rule = read(filters).tools.single { (it.details as CommunityDetails.Filter).title == label }
        try {
            act(filters, CommunityAction.SaveFilter(rule.id, filter.copy(hide = true)))
            assertTrue((read(filters).tools.single { it.id == rule.id }.details as CommunityDetails.Filter).hide)
        } finally {
            act(filters, CommunityAction.DeleteFilter(rule.id))
        }
    }

    @Test
    fun eventsPollInvitationsAttendanceBoardAndCalendarStayWithTheirReader() = runBlocking<Unit> {
        val host = add(HeadlessMy.layla).first
        val guest = add(HeadlessMy.ren).first
        val context = host.context
        val events = EventRepository(engine, database, accounts)
        val settings = EventSettings(
            "Agenda", "Planning", "Asia/Tokyo", 10, "invited", "approved", "readers", "manual",
            EventPlaces(venue = "Library", address = "Main Street"),
        )
        val start = (System.currentTimeMillis() / 60000 + 1440) * 60000
        val date = EventDate(start, start + 3600000)
        val create = EventChange.Create(settings, listOf(date), true)
        val result = events.change(context, null, create, UUID.randomUUID().toString())
        assertEquals(TimelineLoad.Loaded, result.outcome)
        val id = checkNotNull(result.id)
        suspend fun act(action: EventChange, user: SignedInAccount = host) {
            val response = events.change(user.context, id, action, UUID.randomUUID().toString())
            assertEquals(action.toString(), TimelineLoad.Loaded, response.outcome)
        }
        suspend fun read(feed: EventFeed, user: SignedInAccount = host) = events.run {
            assertEquals(feed.toString(), TimelineLoad.Loaded, load(user.context, feed))
            observe(user.context, feed).first()
        }
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val posts = PostRepository(
            engine,
            accounts,
            TimelineSync(engine, database, readers, accounts),
            ThreadSync(engine, database, accounts),
            storage,
        )
        try {
            val details = EventFeed(EventSection.DETAILS, id)
            val original = read(details).events.single()
            assertEquals("unscheduled", original.state)
            act(EventChange.Edit(original, settings.copy(title = "Revised agenda"), null))
            act(EventChange.Invitation(guest.id, true))
            assertEquals(guest.id, read(EventFeed(EventSection.INVITATIONS, id)).people.single().account.id)
            val dates = EventFeed(EventSection.DATES, id)
            val slot = read(dates).dates.single().id
            act(EventChange.AddDate(EventDate(start + 86400000, start + 90000000)))
            act(EventChange.Withdraw(read(dates).dates.single { it.id != slot }.id))
            act(EventChange.Vote(slot, "yes"), guest)
            val ballots = EventFeed(EventSection.VOTES, id, slot, vote = "yes")
            assertEquals(guest.id, read(ballots).people.single().account.id)
            act(EventChange.Confirm(slot))
            act(EventChange.Respond("going"), guest)
            assertEquals("", read(details, guest).events.single().settings.places.venue)
            act(EventChange.Approval(guest.id, true))
            assertEquals("Library", read(details, guest).events.single().settings.places.venue)
            assertTrue(
                read(EventFeed(EventSection.ATTENDEES, id)).people.any {
                    it.account.id == guest.id && it.approved
                },
            )
            assertTrue(checkNotNull(events.calendar(guest.context, id)).contains("BEGIN:VEVENT"))
            val board = EventFeed(EventSection.BOARD, id)
            val post = PostDraft("Agenda question", eventId = id)
            val key = posts.enqueue(context, null, post, "board:$id")
            assertTrue(posts.send(key))
            assertTrue(posts.observe(context).first().isEmpty())
            val item = read(board).posts.single().post
            assertEquals(id, item.eventId)
            assertFalse(item.allowsBoost)
            assertFalse(item.allowsReply)
            assertTrue(TimelineRepository(database).posts(context, HomeTimeline).first().none { it.id == item.id })
            act(EventChange.Approval(guest.id, false))
            act(EventChange.Invitation(guest.id, false))
            act(EventChange.Organizer(guest.id, true))
            assertTrue(read(details, guest).events.single().coorganizer)
            act(EventChange.Organizer(guest.id, false))
            val reminders = EventFeed(EventSection.REMINDERS)
            val old = checkNotNull(read(reminders).reminders)
            try {
                act(EventChange.Reminders(EventReminderSettings(listOf(20))))
                assertEquals(listOf(20), read(reminders).reminders?.minutes)
            } finally {
                act(EventChange.Reminders(old))
            }
        } finally {
            queue.close()
            act(EventChange.Cancel("Integration test finished"))
        }
    }

    @Test
    fun accountToolsReadSettingsAndUpdateOnlyTheChosenNotificationRule() = runBlocking<Unit> {
        val context = add(HeadlessMy.layla).first.context
        val tools = AccountToolRepository(engine, accounts)
        assertTrue(tools.about(context).name.isNotEmpty())
        tools.retention(context)
        assertTrue(tools.delivery(context).any { it.kind == NoticeKind.MENTION })
        tools.subscriptions(context)
        tools.mutedDomains(context)
        tools.featuredTags(context)
        tools.badges(context)
        tools.aliases(context)
        // The account may not make emoji, and the server does not show what it restricts.
        suspend fun refused(status: Int, request: suspend () -> Unit) {
            val failure = runCatching { request() }.exceptionOrNull()
            assertEquals(status, (failure as? AccountToolFailure ?: throw AssertionError(failure)).status)
        }
        refused(403) { tools.ownEmojis(context) }
        refused(403) { tools.emojiRequests(context) }
        refused(404) { tools.restrictions(context) }

        val preferences = tools.preferences(context)
        val replies = preferences.rules.getValue(Interaction.REPLY)
        val change = AudienceRule(Audience.MENTIONED, Audience.EVERYONE)
            .takeIf { it != replies } ?: AudienceRule(Audience.FOLLOWERS, Audience.EVERYONE)
        try {
            tools.change(context, PreferenceChange.Rule(Interaction.REPLY, change))
            assertEquals(
                preferences.copy(rules = preferences.rules + (Interaction.REPLY to change)),
                tools.preferences(context),
            )
        } finally {
            tools.change(context, PreferenceChange.Rule(Interaction.REPLY, replies))
        }
        val original = tools.noticeRules(context)
        val before = original.getValue(NoticeSender.NEW_ACCOUNT)
        val after = if (before == NoticeRule.ACCEPT) NoticeRule.FILTER else NoticeRule.ACCEPT
        try {
            tools.setNoticeRule(context, NoticeSender.NEW_ACCOUNT, after)
            assertEquals(original + (NoticeSender.NEW_ACCOUNT to after), tools.noticeRules(context))
        } finally {
            tools.setNoticeRule(context, NoticeSender.NEW_ACCOUNT, before)
        }
    }

    @Test
    fun voiceSessionsReceiveRoomStateAndRespectTheCurrentSessionOnLeave() = runBlocking<Unit> {
        val host = add(HeadlessMy.Person("hana")).first.context
        val guest = add(HeadlessMy.ren).first.context
        val rooms = VoiceRepository(engine, accounts, database)
        val settings = VoiceSettings("Listening together", speakers = "manual", capacity = 4)
        suspend fun listed(context: ReaderContext, query: RoomQuery): List<RoomEntry> {
            rooms.load(context, query)
            return checkNotNull(rooms.list(context, query).first()).entries
        }
        suspend fun seen(context: ReaderContext, id: String): RoomView {
            rooms.loadRoom(context, id)
            return checkNotNull(rooms.room(context, id).first())
        }
        val opened = rooms.open(host, settings)
        val id = opened.room.id
        try {
            assertTrue(listed(guest, RoomQuery()).any { it.id == id })
            rooms.edit(host, id, settings, settings.copy(description = "Music"))
            val joined = rooms.join(guest, id)
            assertEquals("Music", joined.room.settings.description)
            assertFalse(joined.grant.json.isBlank())
            val state = CompletableDeferred<RoomEvent.State>()
            val mic = CompletableDeferred<RoomEvent.Microphone>()
            val reaction = CompletableDeferred<RoomEvent.Reaction>()
            val stream = launch {
                rooms.stream(guest, id, joined.session) { event ->
                    if (event is RoomEvent.State) state.complete(event)
                    if (event is RoomEvent.Microphone && event.on) mic.complete(event)
                    if (event is RoomEvent.Reaction) reaction.complete(event)
                }
            }
            try {
                val live = withTimeout(15000) { state.await() }
                assertTrue(live.room.people.any { it.session == joined.session })
                rooms.heartbeat(guest, id, joined.session)
                val picker = ComposerRepository(accounts, engine)
                val emoji = picker.emoji(host).first()
                rooms.act(host, id, RoomAction.REACT, emoji.code)
                val received = withTimeout(15000) { reaction.await() }
                assertEquals(host.accountId, received.participant)
                assertEquals(emoji.code, received.emoji)
                val image = picker.emoji(guest).first { it.code == received.emoji }.custom()
                assertEquals(emoji.image, image?.url)
                assertEquals(emoji.staticImage, image?.staticUrl)
                rooms.mic(host, id, opened.session, true)
                assertEquals(host.accountId, withTimeout(15000) { mic.await() }.participant)
                rooms.mic(host, id, opened.session, false)
                rooms.act(guest, id, RoomAction.RAISE)
                rooms.act(host, id, RoomAction.GRANT, checkNotNull(guest.accountId))
                rooms.act(guest, id, RoomAction.SPEAK)
                assertTrue(checkNotNull(seen(host, id).room).people.single { it.id == guest.accountId }.speaker)
                rooms.act(guest, id, RoomAction.LISTEN)
            } finally {
                stream.cancelAndJoin()
            }
            val replacement = rooms.join(guest, id)
            rooms.leave(guest, id, joined.session)
            rooms.heartbeat(guest, id, replacement.session)
            rooms.leave(guest, id, replacement.session)
            assertEquals(1, seen(host, id).room?.count)
        } finally {
            rooms.act(host, id, RoomAction.END)
        }
        assertEquals(false, seen(guest, id).summary?.available)
        val history = listed(host, RoomQuery(history = true)).single { it.id == id }
        assertFalse(history.available)
        assertTrue(history.endedAt != null)
        assertEquals("host", history.endReason)
    }

    @Test
    fun aPollVoteAndAccountChangesUpdateTheOpenProfile() = runBlocking<Unit> {
        val (reader, _) = add(HeadlessMy.layla)
        val other = tokensOf(HeadlessMy.ren)
        val context = reader.context
        val social = SocialRepository(engine, database, accounts)
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val actions = SocialActionRepository(engine, accounts, database, storage, social::relationship)
        val id = HeadlessMy.changePost(other.accessToken, text = "Choose", poll = listOf("One", "Two"))
        try {
            val search = SocialFeed(SocialKind.ACCOUNTS, "ren")
            assertEquals(TimelineLoad.Loaded, social.load(context, search))
            val ren = social.observe(context, search).first().accounts.first { it.handle == "@ren" }
            val profile = SocialFeed(SocialKind.PROFILE, ren.id)
            assertEquals(TimelineLoad.Loaded, social.load(context, profile))
            val page = social.observe(context, profile)
            suspend fun poll() = checkNotNull(page.first().posts.single { it.id == id }.post.poll)
            val before = poll()
            assertFalse(before.voted)
            val vote = SocialAction(ActionKind.VOTE, id, choices = listOf(1), pollId = before.id)
            assertEquals(TimelineLoad.Loaded, actions.act(context, vote))
            assertTrue(poll().voted)
            assertEquals(listOf("Two"), poll().options.filter { it.chosen }.map { it.title })
            suspend fun relationship(kind: ActionKind) {
                assertEquals(TimelineLoad.Loaded, actions.act(context, SocialAction(kind, ren.id)))
                for (row in actions.pending(context).first()) assertTrue(actions.send(row.id))
                assertTrue(actions.pending(context).first().isEmpty())
            }
            val person = SocialFeed(SocialKind.ACCOUNT, ren.id)
            assertEquals(TimelineLoad.Loaded, social.load(context, person))
            suspend fun relation() = checkNotNull(social.observe(context, person).first().profile?.relation)
            if (!relation().following && !relation().requested) {
                try {
                    relationship(ActionKind.FOLLOW)
                    assertTrue(relation().following || relation().requested)
                } finally {
                    relationship(ActionKind.UNFOLLOW)
                }
                assertFalse(relation().following)
            }
            if (!relation().muting) {
                try {
                    relationship(ActionKind.MUTE)
                    assertTrue(relation().muting)
                } finally {
                    relationship(ActionKind.UNMUTE)
                }
                assertFalse(relation().muting)
            }
        } finally {
            queue.close()
            HeadlessMy.changePost(other.accessToken, id)
        }
    }

    @Test
    fun searchProfileSavedPostsAndDirectMessagesUseTheSignedInAccount() = runBlocking<Unit> {
        val (reader, tokens) = add(HeadlessMy.layla)
        val other = tokensOf(HeadlessMy.ren)
        val context = reader.context
        val social = SocialRepository(engine, database, accounts)
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val actions = SocialActionRepository(engine, accounts, database, storage, social::relationship)
        suspend fun page(kind: SocialKind, value: String = ""): SocialPage {
            val feed = SocialFeed(kind, value)
            assertEquals(kind.name, TimelineLoad.Loaded, social.load(context, feed))
            return social.observe(context, feed).first()
        }
        val id = HeadlessMy.changePost(tokens.accessToken, text = "A saved post")
        try {
            val ren = page(SocialKind.ACCOUNTS, "ren").accounts.first { it.handle == "@ren" }
            assertEquals(ren.id, page(SocialKind.ACCOUNTS, checkNotNull(ren.url)).accounts.single().id)
            assertEquals(ren.id, page(SocialKind.ACCOUNT, ren.id).profile?.account?.id)
            for (scope in ProfileScope.entries) {
                val tag = "demo".takeIf { scope == ProfileScope.TAGGED }
                val feed = SocialFeed(SocialKind.PROFILE, reader.id, scope, tag)
                assertEquals(scope.name, TimelineLoad.Loaded, social.load(context, feed))
                val posts = social.observe(context, feed).first().posts
                assertEquals(scope in listOf(ProfileScope.POSTS, ProfileScope.REPLIES), posts.any { it.id == id })
            }
            assertTrue(page(SocialKind.PROFILE, reader.id).posts.any { it.id == id })
            suspend fun change(kind: ActionKind, text: String = "") {
                assertEquals(kind.name, TimelineLoad.Loaded, actions.act(context, SocialAction(kind, id, text)))
                for (pending in actions.pending(context).first()) assertTrue(actions.send(pending.id))
                assertTrue(actions.pending(context).first().isEmpty())
            }
            change(ActionKind.PIN)
            val pinned = page(SocialKind.PROFILE, reader.id)
            assertTrue(id in pinned.pinnedIds)
            assertEquals(1, pinned.posts.count { it.id == id })
            change(ActionKind.UNPIN)
            assertFalse(id in page(SocialKind.PROFILE, reader.id).pinnedIds)
            change(ActionKind.BOOKMARK)
            assertTrue(page(SocialKind.BOOKMARKS).posts.any { it.id == id && it.post.bookmarked })
            change(ActionKind.FAVOURITE)
            assertTrue(page(SocialKind.FAVOURITES).posts.any { it.id == id && it.post.favourited })
            change(ActionKind.UNFAVOURITE)
            change(ActionKind.UNBOOKMARK)
            assertTrue(page(SocialKind.BOOKMARKS).posts.none { it.id == id })
            val dm = HeadlessMy.changePost(other.accessToken, text = "@layla A direct message", visibility = "direct")
            try {
                val message = page(SocialKind.MESSAGES).messages.single { it.post.id == dm }
                assertTrue(message.unread)
                assertEquals(TimelineLoad.Loaded, social.conversation(context, message.id, hide = false))
                assertFalse(page(SocialKind.MESSAGES).messages.single { it.id == message.id }.unread)
                assertEquals(TimelineLoad.Loaded, social.conversation(context, message.id, hide = true))
                assertTrue(page(SocialKind.MESSAGES).messages.none { it.id == message.id })
            } finally {
                HeadlessMy.changePost(other.accessToken, dm)
            }
        } finally {
            queue.close()
            HeadlessMy.changePost(tokens.accessToken, id)
        }
    }

    @Test
    fun anOfflinePostSurvivesReopeningAndReceivesAReplyWithMedia() = runBlocking<Unit> {
        val (account, tokens) = add(HeadlessMy.layla)
        val context = account.context
        val queue = Room.inMemoryDatabaseBuilder<OutboxDatabase>().setDriver(BundledSQLiteDriver()).build()
        val storage = OutboxStorage(queue, folder.newFolder(), PostScheduler { _, _ -> })
        val timelines = TimelineSync(engine, database, readers, accounts)
        val home = TimelineRepository(database).posts(context, HomeTimeline)
        fun repository() = PostRepository(engine, accounts, timelines, ThreadSync(engine, database, accounts), storage)
        val created = mutableListOf<String>()
        try {
            val first = repository()
            val text = PostDraft(text = "An offline post", visibility = PostVisibility.UNLISTED, language = "en")
            first.save(context, null, text)
            assertEquals(text, repository().load(context, null))
            offline = true
            val key = first.enqueue(context, null, text)
            assertFalse(first.send(key))
            val reopened = repository()
            assertEquals(key, reopened.observe(context).first().single().id)
            offline = false
            assertTrue(reopened.send(key))
            assertTrue(reopened.send(key))
            assertTrue(reopened.observe(context).first().isEmpty())
            val parent = home.first().single()
            created.add(parent.id)
            val fixtures = File(System.getProperty("mycroblog.fixtures"), "posting")
            val files = listOf("image/png" to "sky.png", "video/mp4" to "pattern.mp4", "audio/mpeg" to "tone.mp3")
            val attachments = files.map { (type, file) ->
                reopened.importMedia(context, type, fixtures.resolve(file).inputStream()).copy(description = file)
            }
            val reply = text.copy(text = "A reply", spoilerText = "Test patterns", media = attachments)
            val second = reopened.enqueue(context, parent.id, reply)
            val finished = withTimeout(120_000) { reopened.send(second) }
            val pending = reopened.observe(context).first()
            assertTrue("Reply delivery failed: ${pending.firstOrNull()?.reason}", finished && pending.isEmpty())
            val child = home.first().first()
            created.add(child.id)
            val thread = ThreadRepository(database).thread(context, parent.id).first()
            assertEquals(listOf(parent.id, child.id), thread.posts.map { it.id })
            assertEquals(listOf(MediaType.IMAGE, MediaType.VIDEO, MediaType.AUDIO), child.media.map { it.type })
            assertEquals(files.map { it.second }, child.media.map { it.description })
            assertTrue(child.contentHidden)
        } finally {
            offline = false
            queue.close()
            for (id in created.asReversed()) HeadlessMy.changePost(tokens.accessToken, id)
        }
    }

    @Test
    fun notificationsFromAnotherAccountArriveWithoutARefresh() = runBlocking<Unit> {
        val (reader, tokens) = add(HeadlessMy.layla)
        val other = tokensOf(HeadlessMy.ren).accessToken
        val context = reader.context
        val sync = TimelineSync(engine, database, readers, accounts)
        val notifications = NotificationRepository(engine, database, accounts, sync)
        val follow = "accounts/${reader.id}/follow"
        HeadlessMy.interact(other, follow, remove = true)
        val stream = launch { notifications.stream(context) }
        val home = launch { sync.stream(context, HomeTimeline) }
        val post = HeadlessMy.changePost(tokens.accessToken, text = "A post for notifications")
        try {
            val state = notifications.state(context)
            val rows = notifications.items(context)
            withTimeout(30_000) { state.first { it.loaded } }
            val before = rows.first().map { it.id }.toSet()
            val mention = HeadlessMy.changePost(other, text = "@${reader.username} See this")
            try {
                HeadlessMy.interact(other, "statuses/$post/favourite")
                HeadlessMy.interact(other, "statuses/$post/boost")
                HeadlessMy.interact(other, follow)
                val expected = setOf("mention", "favourite", "boost", "follow")
                val received = withTimeout(30_000) {
                    rows.first { items ->
                        items.filter { it.id !in before }.map { it.type }.containsAll(expected)
                    }
                }.filter { it.id !in before }
                val mentioned = received.first { it.type == "mention" }
                assertEquals(mention, mentioned.post?.post?.id)
                assertEquals(post, received.first { it.type == "favourite" }.post?.post?.id)
                assertEquals(post, received.first { it.type == "boost" }.post?.post?.id)
                assertEquals("@ren", received.first { it.type == "follow" }.account?.handle)
                assertFalse(mentioned.read)
                withTimeout(10_000) { state.first { it.unreadCount >= 4 } }
                // The count follows its row, and notifications of an earlier run can make up the four before that.
                assertEquals(TimelineLoad.Loaded, notifications.refresh(context))
                val unread = state.first().unreadCount
                assertEquals(NotificationChange(), notifications.markRead(context, listOf(mentioned.id)))
                withTimeout(10_000) {
                    rows.first { items -> items.any { it.id == mentioned.id && it.read } }
                    state.first { it.unreadCount == unread - 1 }
                }
            } finally {
                HeadlessMy.changePost(other, mention)
            }
        } finally {
            home.cancelAndJoin()
            stream.cancelAndJoin()
            HeadlessMy.changePost(tokens.accessToken, post)
            HeadlessMy.interact(other, follow, remove = true)
        }
    }

    @Test
    fun homeFollowsChangesFromAnotherClient() = runBlocking<Unit> {
        val (account, tokens) = add(HeadlessMy.layla)
        val sync = TimelineSync(engine, database, readers, accounts)
        val store = TimelineRepository(database)
        val stream = launch { sync.stream(account.context, HomeTimeline) }
        val posts = store.posts(account.context, HomeTimeline)
        val token = tokens.accessToken
        try {
            withTimeout(30_000) { store.state(account.context, HomeTimeline).first { it.loaded } }
            val id = HeadlessMy.changePost(token, text = "First edition")
            try {
                withTimeout(20_000) { posts.first { it.firstOrNull()?.id == id } }
                HeadlessMy.changePost(token, id, "Second edition")
                withTimeout(20_000) { posts.first { items -> items.any { it.id == id && it.edited } } }
            } finally {
                HeadlessMy.changePost(token, id)
            }
            withTimeout(20_000) { posts.first { items -> items.none { it.id == id } } }
        } finally {
            stream.cancelAndJoin()
        }
    }

    @Test
    fun theCodeOfTheAppsAuthorizeUrlExchangesForTokensOfThePerson() = runBlocking {
        val pkce = Pkce.generate()
        val state = UUID.randomUUID().toString()
        val callback = HeadlessMy.layla.approve(oauth.authorizeUrl(LocalMy.url, pkce, state))
        assertTrue(
            "my redirected to $callback, not to the app's redirect URI ${config.redirectUri}",
            callback.toString().startsWith(config.redirectUri),
        )
        assertEquals(state, callback.parameters["state"])
        assertEquals("the issuer my names", LocalMy.url, callback.parameters["iss"])
        val code = callback.parameters["code"]!!

        val before = System.currentTimeMillis()
        val result = oauth.exchangeCode(LocalMy.url, code, pkce.verifier)
        val tokens = (result as? TokenResult.Issued)?.tokens ?: throw AssertionError("the code exchanged for $result")
        assertTrue("no access token", tokens.accessToken.isNotEmpty())
        assertTrue("no refresh token", tokens.refreshToken.isNotEmpty())
        assertTrue("the access token expires in the past", tokens.expiresAtMillis > before)
        val (status, account) = HeadlessMy.verifyCredentials(tokens.accessToken)
        assertEquals(200, status)
        assertEquals("layla", account!!.getValue("username").jsonPrimitive.content)

        assertEquals(
            "a code exchanged a second time",
            TokenResult.InvalidGrant,
            oauth.exchangeCode(LocalMy.url, code, pkce.verifier),
        )
    }

    @Test
    fun aRefreshIssuesNewTokens() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        val result = oauth.refresh(LocalMy.url, tokens.refreshToken)
        val refreshed = (result as? TokenResult.Issued)?.tokens ?: throw AssertionError("the refresh answered $result")
        assertNotEquals("the refresh token did not change", tokens.refreshToken, refreshed.refreshToken)
        assertEquals("the new access token", 200, status(refreshed.accessToken))
    }

    @Test
    fun aRevokedRefreshTokenGetsInvalidGrant() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        assertTrue("my did not answer the revocation", oauth.revoke(LocalMy.url, tokens.refreshToken))
        assertEquals(TokenResult.InvalidGrant, oauth.refresh(LocalMy.url, tokens.refreshToken))
    }

    /** The timelines the local my offers a signed-in account, read from its instance as it is. */
    private suspend fun offeredToTheSignedIn(): List<PublicTimeline> {
        val instance = HttpClient(OkHttp).use { client ->
            Json.parseToJsonElement(client.get("${LocalMy.url}/api/v1/instance").bodyAsText()).jsonObject
        }
        if (instance.getValue("single_user").jsonPrimitive.boolean) return emptyList()
        val timelines = instance.getValue("timelines").jsonObject
        return PublicTimeline.entries.filter {
            timelines[it.apiName]?.jsonPrimitive?.content in setOf("everyone", "signed_in")
        }
    }

    @Test
    fun anAddedAccountIsThePersonKeepsItsTokensInTheVaultAndReplacesTheReaderOfItsServer() = runBlocking {
        readers.choose(ServerAddress.parse(LocalMy.url)!!)
        assertTrue("the reader of the local my is not shown", accounts.shown.first() is ShownContext.Anonymous)
        val (account, tokens) = add(HeadlessMy.layla)

        val (_, credentials) = HeadlessMy.verifyCredentials(tokens.accessToken)
        assertEquals(credentials!!.getValue("id").jsonPrimitive.content, account.id)
        assertEquals("layla", account.username)
        assertEquals(LocalMy.url, account.origin)
        assertFalse(account.needsSignIn)
        assertEquals("the timelines offered to the account", offeredToTheSignedIn(), account.timelines)
        assertEquals(listOf(account), accounts.accounts.first())
        assertEquals(ShownContext.SignedIn(account), accounts.shown.first())
        assertEquals("the vault holds one account", 1, vault.names().size)
        assertTrue(
            "the vault does not hold the tokens",
            vault.tokens().containsAll(listOf(tokens.accessToken, tokens.refreshToken)),
        )
    }

    @Test
    fun aSessionRefreshesOnceForEveryoneWaitingAndKeepsTheNewTokensInTheVault() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        val session = accounts.session(account.context) ?: throw AssertionError("no session of the added account")
        assertEquals(tokens.accessToken, session.accessToken())

        // Two requests found the access token refused at once: one refresh serves both.
        val results = listOf(
            async { session.refresh(tokens.accessToken) },
            async { session.refresh(tokens.accessToken) },
        ).awaitAll()
        val refreshed = results.map {
            (it as? RefreshResult.Refreshed)?.accessToken ?: throw AssertionError("a refresh answered $it")
        }
        assertEquals("the two waiting requests got different tokens", refreshed[0], refreshed[1])
        val accessToken = refreshed[0]
        assertNotEquals(tokens.accessToken, accessToken)
        assertEquals(accessToken, session.accessToken())
        assertTrue("the vault does not hold the new access token", accessToken in vault.tokens())
        assertFalse("the vault still holds the spent refresh token", tokens.refreshToken in vault.tokens())
        assertEquals("the new access token", 200, status(accessToken))

        // The sign-in goes on: the next refresh works.
        assertTrue(session.refresh(accessToken) is RefreshResult.Refreshed)
        assertFalse(accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun anAccountWhoseRefreshTokenWasRevokedNeedsSignIn() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        // The sign-in ends elsewhere, as when the person revokes the app on the server.
        HeadlessMy.revoke(tokens.refreshToken, config.clientId)

        val session = accounts.session(account.context)!!
        assertEquals(RefreshResult.Expired, session.refresh(tokens.accessToken))
        assertTrue("the account does not need sign-in", accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun theSyncOfAnAccountCarriesItsTokenAndRefreshesBeforeItExpires() = runBlocking {
        val tokens = tokensOf(HeadlessMy.layla)
        // The access token still works on my, but the app takes it for expired.
        val account = added(LocalMy.url, tokens.copy(expiresAtMillis = System.currentTimeMillis()))
        val sync = TimelineSync(engine, database, readers, accounts)
        val timelines = TimelineRepository(database)
        assertTrue("the local my offers no signed-in timeline", account.timelines.isNotEmpty())
        for (timeline in account.timelines) {
            assertEquals("refreshing $timeline", TimelineLoad.Loaded, sync.refresh(account.context, timeline))
            assertTrue("$timeline has no post", timelines.posts(account.context, timeline).first().isNotEmpty())
        }
        assertFalse("the app used the access token it took for expired", tokens.accessToken in vault.tokens())
    }

    @Test
    fun aSyncRefusedWithA401RefreshesAndTriesOnceMore() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        // my refuses the access token the app holds, though it has not expired; its refresh token still works. (Revoking
        // the access token on my would end the refresh token with it.)
        val name = vault.names().single()
        val refused = "my_at_refused"
        vault.write(name, vault.read(name)!!.copy(accessToken = refused))
        assertEquals("the refused access token", 401, status(refused))

        val sync = TimelineSync(engine, database, readers, accounts)
        val timeline = account.timelines.first()
        assertEquals(TimelineLoad.Loaded, sync.refresh(account.context, timeline))
        assertFalse("the vault still holds the refused access token", refused in vault.tokens())
        assertFalse("the vault still holds the spent refresh token", tokens.refreshToken in vault.tokens())
        assertFalse(accounts.accounts.first().single().needsSignIn)
    }

    @Test
    fun signingOutOfOneOfTwoAccountsOnTwoServersLeavesNothingOfIt() = runBlocking {
        val (layla, laylaTokens) = add(HeadlessMy.layla)
        val (ren, renTokens) = add(HeadlessMy.ren, otherOrigin)
        assertEquals(setOf(layla, ren), accounts.accounts.first().toSet())
        assertNotEquals(layla.context, ren.context)

        val sync = TimelineSync(engine, database, readers, accounts)
        val timelines = TimelineRepository(database)
        for (account in listOf(layla, ren)) {
            assertEquals(TimelineLoad.Loaded, sync.refresh(account.context, PublicTimeline.LOCAL))
        }
        val renPost = timelines.posts(ren.context, PublicTimeline.LOCAL).first().first().id
        ThreadSync(engine, database, accounts).refresh(ren.context, renPost)
        accounts.show(ren)
        assertEquals(ShownContext.SignedIn(ren), accounts.shown.first())

        accounts.signOut(ren)

        assertEquals("the accounts after signing out of ren", listOf(layla), accounts.accounts.first())
        assertNotEquals("the signed-out account is still shown", ren.context, accounts.shown.first().context)
        // On my: the tokens are revoked.
        assertEquals("ren's access token after the sign-out", 401, status(renTokens.accessToken, otherOrigin))
        assertEquals(TokenResult.InvalidGrant, oauth.refresh(otherOrigin, renTokens.refreshToken))
        assertTrue("a revocation is left to send", accounts.sendPendingRevocations())
        // On the device: no token, no post, no thread, no preference.
        assertFalse(vault.tokens().any { it == renTokens.accessToken || it == renTokens.refreshToken })
        assertEquals(1, vault.names().size)
        assertEquals(null, accounts.session(ren.context))
        assertTrue(timelines.posts(ren.context, PublicTimeline.LOCAL).first().isEmpty())
        assertTrue(timelines.postStates(ren.context).first().isEmpty())
        assertEquals("the store still names ren's server", emptyList<String>(), database.textsContaining(otherOrigin))
        preferences.close()
        val kept = folder.root.walk().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }
        for (secret in listOf(otherOrigin, renTokens.accessToken, renTokens.refreshToken)) {
            assertFalse("the preferences still hold \"$secret\"", kept.any { secret in it })
        }
        // The other account is as it was.
        assertEquals(200, status(laylaTokens.accessToken))
        assertTrue(timelines.posts(layla.context, PublicTimeline.LOCAL).first().isNotEmpty())
        preferences = ReaderPreferences(folder.newFolder())
    }

    @Test
    fun aSignOutWithNoAnswerRevokesOnceMyAnswers() = runBlocking {
        val (account, tokens) = add(HeadlessMy.layla)
        offline = true
        accounts.signOut(account)

        assertEquals("the accounts after the sign-out", emptyList<SignedInAccount>(), accounts.accounts.first())
        assertTrue("the revocation was not scheduled", revocations.scheduled > 0)
        assertFalse("a revocation with no answer was taken for sent", accounts.sendPendingRevocations())

        offline = false
        assertEquals("the access token before the revocation is sent", 200, status(tokens.accessToken))
        assertTrue("the pending revocation was not sent", accounts.sendPendingRevocations())
        assertEquals("the access token after the revocation", 401, status(tokens.accessToken))
        assertEquals("the vault after the revocation", emptyList<String>(), vault.tokens())
    }
}

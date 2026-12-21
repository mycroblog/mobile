package dev.mycroblog.feature.voice.impl

import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceMedia
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSessionTest {
    private val user = SignedInAccount("https://example.social", "user", "user", "User")
    private val media = Audio()
    private val foreground = Host()
    private val api = Rooms()
    private val signedIn = object : Accounts {
        override val accounts = MutableStateFlow(listOf(user))
        override val shown = emptyFlow<ShownContext>()
        override suspend fun signOut(account: SignedInAccount) {
            accounts.value = emptyList()
        }
        override suspend fun show(account: SignedInAccount) = Unit
        override suspend fun showGuest(context: ReaderContext) = Unit
    }
    private val active = ActiveVoice(api, { media }, signedIn, foreground)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        active.current?.finish(false)
        Dispatchers.resetMain()
    }

    @Test
    fun missingInitialStateReleasesTheCallAndRetryCancelsTheTimeout() = runTest {
        api.sendState = false
        val session = active.start(user.context, "room", null)
        advanceTimeBy(60_001)
        assertTrue(session.closed)
        assertTrue(session.failure != null)
        assertTrue(media.closed)
        assertNull(active.current)
        assertNull(foreground.active)

        api.sendState = true
        val retry = active.start(user.context, "room", null)
        advanceTimeBy(60_001)
        assertTrue(retry.connected)
        assertSame(retry, active.current)
    }

    @Test
    fun returningToTheRoomUsesTheSameConnectionAndLogoutStopsIt() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        assertEquals(session.token, foreground.active)
        assertTrue(session.connected)
        assertFalse(media.mic)
        session.microphone(true)
        runCurrent()
        assertTrue(foreground.capturing)
        assertFalse(media.mic)
        api.ready.complete(Unit)
        runCurrent()
        assertTrue(media.mic)
        advanceTimeBy(15_001)
        assertEquals(1, api.beats)
        val reopened = VoiceViewModel(api, active)
        reopened.attach(user.context, "room")
        assertTrue(reopened.joined)
        assertTrue(reopened.mic)
        assertSame(session, active.current)
        val another = VoiceViewModel(api, active)
        another.attach(user.context.copy(accountId = "other"), "room")
        assertFalse(another.joined)
        assertEquals(1, api.joins)
        signedIn.signOut(user)
        runCurrent()
        assertTrue(media.closed)
        assertNull(foreground.active)
        assertNull(active.current)
        assertFalse(reopened.joined)
    }

    @Test
    fun repeatingTheSameCustomEmojiExtendsItsDisplayFromTheMostRecentReaction() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        val emoji =
            PickerEmoji(
                ":wave_cat:",
                "https://example.org/wave.gif",
                null,
                emptyList(),
                "https://example.org/still.png",
            )
        assertEquals("wave_cat", emoji.custom()?.shortcode)
        assertEquals("https://example.org/still.png", emoji.custom()?.staticUrl)
        val event = RoomEvent.Reaction("user", emoji.code)
        api.emit(event)
        advanceTimeBy(3000)
        api.emit(event)
        advanceTimeBy(1001)
        assertEquals(":wave_cat:", session.reactions["user"])
        advanceTimeBy(3000)
        assertTrue(session.reactions.isEmpty())
    }

    @Test
    fun rejectedPeerSignalKeepsTheRoomButAnExpiredSessionEndsIt() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        media.send("departed")
        media.send("current")
        runCurrent()
        assertEquals(listOf("departed", "current"), api.signals)
        assertTrue(session.connected)
        assertFalse(media.closed)
        media.send("expired")
        runCurrent()
        assertTrue(media.closed)
        assertNull(active.current)
    }

    @Test
    fun failedUnmuteDoesNotEndTheSessionAndCanBeRetried() = runTest {
        val session = active.start(user.context, "room", null)
        api.ready.complete(Unit)
        runCurrent()
        session.microphone(true)
        runCurrent()
        assertTrue(media.mic)
        session.microphone(false)
        runCurrent()
        media.refuseCapture = true
        session.microphone(true)
        runCurrent()
        assertEquals(listOf(true, false, true, false), api.mic)
        assertFalse(media.mic)
        assertFalse(foreground.capturing)
        assertTrue(session.connected)
        assertFalse(media.closed)
        assertSame(session, active.current)
        media.refuseCapture = false
        session.microphone(true)
        runCurrent()
        assertTrue(session.mic)
        assertEquals(1, api.joins)
    }

    @Test
    fun notificationMuteCannotBeOverriddenByALateUnmuteResponse() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        session.microphone(true)
        runCurrent()
        session.microphone(false)
        api.ready.complete(Unit)
        runCurrent()
        assertFalse(foreground.capturing)
        assertFalse(media.mic)
        assertEquals(listOf(true, false), api.mic)
        session.hangUp()
        assertNull(active.current)
        assertNull(foreground.active)
        assertTrue(media.closed)
    }

    @Test
    fun moveKeepsTheForegroundServiceButRequiresFreshConsentAndStartsMuted() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.ready.complete(Unit)
        session.microphone(true)
        runCurrent()
        assertTrue(media.mic)
        assertFalse(session.move("stale", "other"))
        assertTrue(media.mic)
        assertTrue(session.move("session", "other"))
        runCurrent()
        assertEquals(2, api.joins)
        assertEquals(session.token, foreground.active)
        assertEquals("other", session.room?.id)
        assertFalse(media.mic)
        assertFalse(foreground.capturing)
    }

    @Test
    fun serviceFailureDoesNotJoinAndDoesNotLeaveAnActiveCall() = runTest {
        foreground.refuse = true
        val session = active.start(user.context, "room", null)
        runCurrent()
        assertTrue(session.closed)
        assertEquals(0, api.joins)
        assertNull(active.current)
        assertNull(foreground.active)
    }

    private class Host : VoiceForeground {
        var active: String? = null
        var capturing = false
        var refuse = false
        override suspend fun start(token: String) {
            if (refuse) throw SecurityException()
            active = token
        }
        override fun microphone(token: String, on: Boolean) {
            check(token == active)
            capturing = on
        }
        override fun stop(token: String) {
            if (token == active) active = null
            capturing = false
        }
    }

    private class Audio : VoiceMedia {
        var mic = false
        var closed = false
        lateinit var send: (String) -> Unit
        override fun start(
            session: String,
            grant: String,
            send: (String) -> Unit,
            renew: () -> Unit,
            failed: () -> Unit,
        ) {
            this.send = send
        }
        override fun updateGrant(grant: String) = Unit
        override fun interrupted(action: () -> Unit) = Unit
        override fun state(sessions: Map<String, String>, blocked: List<String>, speakers: List<String>) = Unit
        override fun receive(signal: String) = Unit
        var refuseCapture = false
        override fun microphone(enabled: Boolean): Boolean {
            mic = enabled && !refuseCapture
            return mic
        }
        override fun close() {
            closed = true
            mic = false
        }
    }

    private class Rooms : VoiceRooms {
        val mic = mutableListOf<Boolean>()
        val ready = CompletableDeferred<Unit>()
        var sendState = true
        var beats = 0
        var joins = 0
        private val me = RoomMember("user", "@user", true, false, false, false, false, "session")
        private val room = Room("room", VoiceSettings(), "host", 1, listOf(me), true)
        override suspend fun join(context: ReaderContext, id: String): RoomJoin {
            joins++
            return RoomJoin(room.copy(id = id), "session", RoomGrant("grant", System.currentTimeMillis() + 3_600_000))
        }
        lateinit var emit: suspend (RoomEvent) -> Unit
        override suspend fun stream(
            context: ReaderContext,
            id: String,
            session: String,
            emit: suspend (RoomEvent) -> Unit,
        ) {
            this.emit = emit
            if (sendState) emit(RoomEvent.State(room.copy(id = id)))
            awaitCancellation()
        }
        override suspend fun mic(context: ReaderContext, id: String, session: String, on: Boolean) {
            mic += on
            if (on) ready.await()
        }
        override suspend fun heartbeat(context: ReaderContext, id: String, session: String) {
            beats++
        }
        override suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String?) = Unit
        override suspend fun room(context: ReaderContext, id: String) = room
        override suspend fun summary(context: ReaderContext, id: String) = error("summary")
        override suspend fun list(context: ReaderContext, history: Boolean, tag: String, cursor: String?) =
            RoomPage(emptyList(), null)
        override suspend fun open(context: ReaderContext, settings: VoiceSettings) = error("open")
        override suspend fun edit(context: ReaderContext, id: String, settings: VoiceSettings) = error("edit")
        override suspend fun renew(context: ReaderContext, id: String, session: String) = error("renew")
        val signals = mutableListOf<String>()
        override suspend fun signal(context: ReaderContext, id: String, json: String) {
            signals += json
            if (json == "departed") throw VoiceFailure(TimelineFailure.Unexpected, 422)
            if (json == "expired") throw VoiceFailure(TimelineFailure.Unexpected, 404)
        }
        override suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String) = error("act")
        override suspend fun invitations(context: ReaderContext, id: String, cursor: String?) = error("invitations")
        override suspend fun search(context: ReaderContext, query: String) = emptyList<Account>()
    }
}

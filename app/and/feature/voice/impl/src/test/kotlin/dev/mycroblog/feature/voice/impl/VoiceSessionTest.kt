package dev.mycroblog.feature.voice.impl

import androidx.lifecycle.SavedStateHandle
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.RoomView
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceMedia
import dev.mycroblog.core.model.VoicePreferences
import dev.mycroblog.core.model.VoiceProcessing
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.model.VoiceSound
import dev.mycroblog.core.social.Writes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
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
    private val preferences = object : VoicePreferences {
        override val processing = MutableStateFlow(VoiceProcessing())
        override suspend fun choose(processing: VoiceProcessing) {
            this.processing.value = processing
        }
    }
    private val signedIn = object : Accounts {
        override val accounts = MutableStateFlow(listOf(user))
        override val shown = emptyFlow<ShownContext>()
        override suspend fun signOut(account: SignedInAccount) {
            accounts.value = emptyList()
        }
        override suspend fun show(account: SignedInAccount) = Unit
        override suspend fun showGuest(context: ReaderContext) = Unit
    }
    private val active = ActiveVoice(api, { media }, signedIn, foreground, preferences)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        active.current?.finish(false, RoomExit.LEFT)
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
        val writes = Writes(signedIn)
        val reopened = VoiceRoomViewModel(user.context, "room", api, active, writes)
        reopened.attach()
        assertTrue(reopened.joined)
        assertTrue(reopened.session?.mic == true)
        assertSame(session, active.current)
        val other = user.context.copy(accountId = "other")
        val another = VoiceRoomViewModel(other, "room", api, active, writes)
        another.attach()
        assertFalse(another.joined)
        assertEquals(1, api.joins)
        signedIn.signOut(user)
        runCurrent()
        assertTrue(media.closed)
        assertNull(foreground.active)
        assertNull(active.current)
        assertFalse(reopened.joined)
        assertEquals(RoomExit.LEFT, reopened.session?.exit)
    }

    @Test
    fun theProcessingOfTheMicrophoneReachesTheCallAndTheNextOne() = runTest {
        val quiet = VoiceProcessing(automaticVolume = false)
        preferences.processing.value = quiet
        val session = active.start(user.context, "room", null)
        runCurrent()
        assertEquals(quiet, media.processing)
        val raw = quiet.copy(reduction = false)
        session.process(raw)
        assertEquals(raw, media.processing)
        runCurrent()
        assertEquals(raw, preferences.processing.value)
        session.finish(false, RoomExit.LEFT)
        media.processing = null
        assertEquals(raw, active.start(user.context, "room", null).also { runCurrent() }.processing)
        assertEquals(raw, media.processing)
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
        media.send("session", "departed")
        media.send("session", "current")
        runCurrent()
        assertEquals(listOf("departed", "current"), api.signals)
        assertTrue(session.connected)
        assertFalse(media.closed)
        media.send("someone who left", "late")
        runCurrent()
        assertEquals(2, api.signals.size)
        media.send("session", "expired")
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

    @Test
    fun aNetworkThatComesAndGoesDoesNotEndTheCall() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.renewable = true
        api.refuse = VoiceFailure(TimelineFailure.NoAnswer)
        media.send("session", "offer")
        media.renew()
        advanceTimeBy(20_000)
        assertFalse(session.closed)
        assertTrue(api.keys.size > 1)
        assertEquals(1, api.keys.distinct().size)
        assertTrue(api.renewals > 1)
        api.refuse = null
        advanceTimeBy(10_001)
        assertEquals(listOf("offer"), api.signals)
        val renewals = api.renewals
        advanceTimeBy(30_000)
        assertEquals(renewals, api.renewals)
        assertSame(session, active.current)
        session.hangUp()
    }

    @Test
    fun aRenewalTheServerRefusesForGoodEndsTheCall() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.refuse = VoiceFailure(TimelineFailure.Unexpected, 404)
        media.renew()
        runCurrent()
        assertTrue(session.closed)
        assertEquals(RoomExit.LOST, session.exit)
        assertNull(active.current)
    }

    @Test
    fun theCallTellsThatItReconnectsUntilTheRoomAnswersAgain() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        assertFalse(session.reconnecting)
        api.emit(RoomEvent.Interrupted)
        assertTrue(session.reconnecting)
        assertFalse(session.closed)
        api.emit(RoomEvent.State(checkNotNull(session.room)))
        assertFalse(session.reconnecting)
    }

    @Test
    fun leavingWithoutANetworkEndsTheCallAtOnce() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.refuse = VoiceFailure(TimelineFailure.NoAnswer)
        session.hangUp()
        assertTrue(session.closed)
        assertEquals(RoomExit.LEFT, session.exit)
        assertTrue(media.closed)
        assertNull(active.current)
        assertNull(foreground.active)
    }

    @Test
    fun audioPausedByAnotherAppStaysInTheCallAndResumes() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        media.sound.value = VoiceSound(paused = true)
        runCurrent()
        assertTrue(session.sound.paused)
        assertFalse(session.closed)
        session.resume()
        runCurrent()
        assertEquals(1, media.resumed)
        assertFalse(session.sound.paused)
    }

    @Test
    fun theLobbyStaysOnItsListWhileACallRuns() = runTest {
        active.start(user.context, "room", null)
        runCurrent()
        val lobby = VoiceLobbyViewModel(user.context, api, active, SavedStateHandle())
        lobby.refresh(pulled = false)
        runCurrent()
        assertEquals(emptyList<Any>(), lobby.page?.entries)
        lobby.show(RoomQuery(tag = "music"))
        assertNull(lobby.page)
        runCurrent()
        assertEquals(listOf("", "music"), api.lists)
        assertEquals("room", active.current?.room?.id)
    }

    @Test
    fun anAnswerWithoutSessionsKeepsTheMicrophoneAndTheSignals() = runTest {
        api.ready.complete(Unit)
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.answer = { api.told(speaker = true, sessions = false) }
        VoiceRoomViewModel(user.context, "room", api, active, Writes(signedIn)).act(RoomAction.SPEAK)
        runCurrent()
        assertEquals(listOf("session", "peer"), session.room?.people?.map { it.session })
        session.microphone(true)
        runCurrent()
        assertTrue(session.mic)
        media.send("peer", "offer")
        runCurrent()
        assertEquals(listOf("offer"), api.signals)
    }

    @Test
    fun anAnswerThatAStateOvertookIsDropped() = runTest {
        api.ready.complete(Unit)
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        val newer = api.told(speaker = true)
        api.answer = {
            api.emit(RoomEvent.State(newer))
            api.told(speaker = false, sessions = false)
        }
        VoiceRoomViewModel(user.context, "room", api, active, Writes(signedIn)).act(RoomAction.RAISE)
        runCurrent()
        assertEquals(newer, session.room)
        session.microphone(true)
        runCurrent()
        assertTrue(session.mic)
        media.send("peer", "offer")
        runCurrent()
        assertEquals(listOf("offer"), api.signals)
    }

    private fun screen() = VoiceRoomViewModel(user.context, "room", api, active, Writes(signedIn))

    @Test
    fun onePressMakesASpeakerWithTheMicrophoneOn() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        val sent = CompletableDeferred<Unit>()
        api.answer = {
            sent.await()
            api.told(speaker = true, sessions = false)
        }
        val model = screen()
        model.speak(record = true)
        runCurrent()
        assertTrue(model.startingToSpeak)
        assertFalse(foreground.capturing)
        sent.complete(Unit)
        api.ready.complete(Unit)
        runCurrent()
        assertTrue(session.mic && media.mic)
        assertFalse(model.startingToSpeak)
        assertEquals(listOf(true), api.mic)
    }

    @Test
    fun onePressWaitsForTheStateWhenAnOlderOneOvertookTheAnswer() = runTest {
        api.ready.complete(Unit)
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.answer = {
            api.emit(RoomEvent.State(api.told(speaker = false)))
            api.told(speaker = true, sessions = false)
        }
        val model = screen()
        model.speak(record = true)
        runCurrent()
        assertTrue(model.startingToSpeak)
        assertFalse(session.mic)
        api.emit(RoomEvent.State(api.told(speaker = true)))
        runCurrent()
        assertTrue(session.mic && media.mic)
    }

    @Test
    fun aRefusedPermissionMakesASpeakerWithTheMicrophoneOff() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.answer = { api.told(speaker = true, sessions = false) }
        val model = screen()
        model.speak(record = false)
        runCurrent()
        assertTrue(session.speaking)
        assertFalse(session.mic || media.mic || foreground.capturing || model.startingToSpeak)
        assertTrue(api.mic.isEmpty())
    }

    @Test
    fun aRefusedRequestLeavesTheMicrophoneOffAlsoWhenAHostAllowsItLater() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.answer = { throw VoiceFailure(TimelineFailure.Unexpected, 409) }
        val model = screen()
        model.speak(record = true)
        runCurrent()
        assertTrue(model.changes.failure != null)
        assertFalse(model.startingToSpeak)
        api.emit(RoomEvent.State(api.told(speaker = true)))
        runCurrent()
        assertTrue(session.connected && session.speaking)
        assertFalse(session.mic || media.mic || foreground.capturing)
        assertTrue(api.mic.isEmpty())
    }

    @Test
    fun aCallThatEndedMeanwhileLeavesTheMicrophoneOff() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.answer = {
            session.hangUp()
            api.told(speaker = true, sessions = false)
        }
        val model = screen()
        model.speak(record = true)
        runCurrent()
        assertTrue(session.closed)
        assertFalse(session.mic || media.mic || foreground.capturing || model.startingToSpeak)
        assertTrue(api.mic.isEmpty())
    }

    @Test
    fun aRecordingThatFailsTurnsTheMicrophoneOffHereAndOnTheServer() = runTest {
        api.ready.complete(Unit)
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = true)))
        session.microphone(true)
        runCurrent()
        assertTrue(session.mic)
        media.unrecorded()
        runCurrent()
        assertFalse(session.mic || media.mic || foreground.capturing)
        assertEquals(listOf(true, false), api.mic)
        assertEquals(TimelineFailure.Unexpected, session.failure)
        // Another attempt is possible, and a late error of the first one changes nothing once it is off.
        session.microphone(true)
        runCurrent()
        assertTrue(session.mic && session.failure == null)
        session.microphone(false)
        media.unrecorded()
        runCurrent()
        assertEquals(null, session.failure)
        assertFalse(session.closed)
    }

    @Test
    fun aHostsPermissionAloneLeavesTheMicrophoneOff() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.State(api.told(speaker = false)))
        api.emit(RoomEvent.State(api.told(speaker = true)))
        runCurrent()
        assertTrue(session.speaking)
        assertFalse(session.mic || media.mic || foreground.capturing)
        assertTrue(api.mic.isEmpty())
    }

    @Test
    fun aStateSetsTheMicrophonesAndALaterEventChangesThem() = runTest {
        api.sendState = false
        val session = active.start(user.context, "room", null)
        runCurrent()
        val (me, peer) = api.told(speaker = true).people
        assertEquals(null, session.microphone(peer))
        val state = RoomEvent.State(api.told(speaker = true, microphones = setOf("peer")))
        api.emit(state)
        assertEquals(setOf("peer"), session.live)
        assertEquals(listOf(false, true), listOf(me, peer).map(session::microphone))
        api.emit(RoomEvent.Microphone("peer", false))
        assertTrue(session.live.isEmpty())
        // What changed while the stream was away comes with its first state.
        api.emit(RoomEvent.Microphone("user", true))
        api.emit(RoomEvent.Interrupted)
        api.emit(state)
        assertEquals(setOf("peer"), session.live)
    }

    @Test
    fun aStateWithoutMicrophonesKeepsWhatTheEventsTold() = runTest {
        val session = active.start(user.context, "room", null)
        runCurrent()
        api.emit(RoomEvent.Microphone("user", true))
        api.emit(RoomEvent.Microphone("peer", true))
        api.emit(RoomEvent.State(api.told(speaker = false)))
        assertEquals(setOf("peer"), session.live)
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
        var resumed = 0
        lateinit var renew: () -> Unit
        override val sound = MutableStateFlow(VoiceSound())
        lateinit var send: (String, String) -> Unit
        override fun start(
            session: String,
            grant: String,
            send: (String, String) -> Unit,
            renew: () -> Unit,
            failed: () -> Unit,
        ) {
            this.send = send
            this.renew = renew
        }
        override fun updateGrant(grant: String) = Unit
        override fun interrupted(action: () -> Unit) = Unit
        lateinit var unrecorded: () -> Unit
        override fun unrecorded(action: () -> Unit) {
            unrecorded = action
        }

        /** Like the real audio, it captures only while the roster has this account as a speaker. */
        private var speaks = false
        override fun state(sessions: Map<String, String>, blocked: List<String>, speakers: List<String>) {
            speaks = sessions["session"] == "user" && "user" in speakers
        }
        override fun receive(signal: String) = Unit
        var processing: VoiceProcessing? = null
        override fun process(processing: VoiceProcessing) {
            this.processing = processing
        }
        var refuseCapture = false
        override fun microphone(enabled: Boolean): Boolean {
            mic = enabled && speaks && !refuseCapture
            return mic
        }
        override fun resume() {
            resumed++
            sound.value = sound.value.copy(paused = false)
        }
        override fun play(output: AudioOutput) = Unit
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
        var renewals = 0

        /** Without a new grant every call ends within the hour, and so does the virtual time of its test. */
        var renewable = false
        var leaves = 0

        /** What every request about the call is answered with, when it is refused. */
        var refuse: VoiceFailure? = null
        var joins = 0
        private val account = Account(
            id = "user",
            handle = "@user",
            displayName = emptyList(),
            url = null,
            avatar = null,
            emojis = emptyList(),
        )
        private val me = RoomMember(account, true, false, false, false, false, "session")
        private val room = Room("room", VoiceSettings(), account.copy(id = "host"), 1, listOf(me), true)

        /** The room with someone else in it, as a state tells it, or without [sessions] as an operation answers it. */
        fun told(speaker: Boolean, sessions: Boolean = true, microphones: Set<String>? = null): Room {
            val peer = RoomMember(account.copy(id = "peer"), true, false, false, false, false, "peer")
            val people = listOf(me.copy(speaker = speaker), peer).map {
                it.copy(session = it.session.takeIf { sessions }, microphone = microphones?.contains(it.id))
            }
            return room.copy(people = people)
        }
        var answer: suspend () -> Room? = { error("act") }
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
            refuse?.let { throw it }
        }
        override suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String?) {
            leaves++
            refuse?.let { throw it }
        }
        override fun room(context: ReaderContext, id: String) = flowOf(RoomView(room))
        override suspend fun loadRoom(context: ReaderContext, id: String) = Unit
        override fun list(context: ReaderContext, query: RoomQuery) = flowOf(RoomPage(emptyList(), null))
        override suspend fun load(context: ReaderContext, query: RoomQuery, older: Boolean) {
            lists += query.tag
        }
        val lists = mutableListOf<String>()
        override suspend fun open(context: ReaderContext, settings: VoiceSettings) = error("open")
        override suspend fun edit(
            context: ReaderContext,
            id: String,
            original: VoiceSettings,
            settings: VoiceSettings,
        ) = error("edit")
        override suspend fun renew(context: ReaderContext, id: String, session: String): RoomGrant {
            renewals++
            refuse?.let { throw it }
            check(renewable)
            return RoomGrant("grant", System.currentTimeMillis() + 3_600_000)
        }
        val keys = mutableListOf<String>()
        val signals = mutableListOf<String>()
        override suspend fun signal(context: ReaderContext, id: String, json: String, key: String) {
            keys += key
            refuse?.let { throw it }
            signals += json
            if (json == "departed") throw VoiceFailure(TimelineFailure.Unexpected, 422)
            if (json == "expired") throw VoiceFailure(TimelineFailure.Unexpected, 404)
        }
        override suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String) = answer()
        override fun invitations(context: ReaderContext, id: String) = error("invitations")
        override suspend fun loadInvitations(context: ReaderContext, id: String, older: Boolean) = error("load")
    }
}

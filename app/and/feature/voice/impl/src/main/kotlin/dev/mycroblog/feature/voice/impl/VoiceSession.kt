package dev.mycroblog.feature.voice.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceMediaFactory
import dev.mycroblog.core.model.VoicePreferences
import dev.mycroblog.core.model.VoiceProcessing
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.model.VoiceSound
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Activity-independent execution is available only for a room explicitly joined by the user. */
interface VoiceForeground {
    suspend fun start(token: String)
    fun microphone(token: String, on: Boolean)
    fun stop(token: String)
}

/** Shows the call [token], and turns its microphone on once the app may use it when [unmute]. */
data class CallReturn(val token: String, val unmute: Boolean)

@Singleton
class ActiveVoice @Inject constructor(
    private val api: VoiceRooms,
    private val factory: VoiceMediaFactory,
    private val accounts: Accounts,
    private val foreground: VoiceForeground,
    private val preferences: VoicePreferences,
) {
    var current by mutableStateOf<VoiceSession?>(null)
        private set

    /** A request to show the call, from outside its screen. */
    val returnToCall = MutableStateFlow<CallReturn?>(null)

    /** Shows the screen of the current call. */
    fun show(unmute: Boolean = false) {
        returnToCall.value = current?.let { CallReturn(it.token, unmute) }
    }

    internal fun start(context: ReaderContext, target: String?, create: VoiceSettings?): VoiceSession {
        check(current == null)
        val session = VoiceSession(context, target, api, factory, foreground, preferences) { ended ->
            if (current === ended) {
                current = null
                returnToCall.value = null
            }
        }
        current = session
        session.start(accounts, create)
        return session
    }
}

class VoiceSession internal constructor(
    val context: ReaderContext,
    target: String?,
    private val api: VoiceRooms,
    private val factory: VoiceMediaFactory,
    private val foreground: VoiceForeground,
    private val preferences: VoicePreferences,
    private val release: (VoiceSession) -> Unit,
) {
    // Never expose the server session, account key, or grant through a system intent.
    val token = UUID.randomUUID().toString()
    var target by mutableStateOf(target)
        private set
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var room by mutableStateOf<Room?>(null)
        private set

    /** How many states of the room arrived: an answer to a request from before the last one can be older than it. */
    internal val states get() = arrivals.value
    private val arrivals = MutableStateFlow(0)
    var failure by mutableStateOf<TimelineFailure?>(null)
    var closed by mutableStateOf(false)
        private set
    var starting by mutableStateOf(true)
        private set
    var mic by mutableStateOf(false)
        private set
    private var capturing by mutableStateOf(false)
    val mutingAvailable get() = capturing
    var live by mutableStateOf(emptySet<String>())
    var reactions by mutableStateOf(emptyMap<String, String>())
    var connected by mutableStateOf(false)
    var sound by mutableStateOf(VoiceSound())
        private set
    var processing by mutableStateOf(VoiceProcessing())
        private set
    private var interrupted by mutableStateOf(false)

    /** Whether the microphone of [person] is on, or null while no state of the call told it. */
    internal fun microphone(person: RoomMember): Boolean? = if (connected) person.id in live else null

    /** The room is not left, and its connection is made again. */
    val reconnecting get() = connected && (interrupted || sound.reconnecting)

    /** How the call ended, once it is [closed]. */
    var exit by mutableStateOf<RoomExit?>(null)
        private set

    private var call by mutableStateOf<Call?>(null)
    val joined get() = call != null
    private var micRevision = 0

    private inner class Call(val context: ReaderContext, val entry: RoomJoin) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val media = factory.create()
        val signals = Mutex()
        val microphoneChanges = Mutex()
        var renewal: Job? = null
        var waitingForState: Job? = null
        val reactionTimers = mutableMapOf<String, Job>()
        val id = entry.room.id
        val session = entry.session
    }

    val movableSession: String?
        get() {
            val current = call ?: return null
            val state = room ?: return null
            if (state.host.id == context.accountId || starting || closed) return null
            return current.session.takeIf { session ->
                state.people.firstOrNull { it.session == session && it.id == context.accountId }?.hosting == false
            }
        }

    private var departing: Call? = null

    /** Replace just the call under the existing foreground service. Only a confirmation for this exact
     * session authorizes the move. The server leaves the former room when the new join succeeds. */
    internal fun move(previous: String, destination: String): Boolean {
        val old = call ?: return false
        if (movableSession != previous || old.id == destination) return false
        silence()
        departing = old
        call = null
        old.scope.cancel()
        old.media.close()
        connected = false
        interrupted = false
        sound = VoiceSound()
        live = emptySet()
        reactions = emptyMap()
        failure = null
        target = destination
        room = null
        arrivals.value++
        starting = true
        connect(null, false)
        return true
    }

    internal fun start(accounts: Accounts, create: VoiceSettings?) {
        connect(create, true)
        lifetime.launch {
            processing = preferences.processing.first()
            call?.media?.process(processing)
        }
        lifetime.launch {
            accounts.accounts.first { list -> list.none { it.context == context && !it.needsSignIn } }
            finish(false, RoomExit.LEFT)
        }
    }

    private fun connect(create: VoiceSettings?, startService: Boolean) {
        lifetime.launch {
            try {
                if (startService) foreground.start(token)
                val entry = if (create != null) api.open(context, create) else api.join(context, checkNotNull(target))
                departing = null
                if (!closed) begin(context, entry)
            } catch (e: CancellationException) {
                finish(true, RoomExit.LEFT)
                throw e
            } catch (e: Exception) {
                failure = (e as? VoiceFailure)?.failure ?: TimelineFailure.Unexpected
                finish(true, RoomExit.LOST)
            } finally {
                starting = false
            }
        }
    }

    /**
     * Makes [nextHost] the host and leaves. Unlike [hangUp] it waits for the server, which can refuse the new host:
     * the call then goes on.
     */
    suspend fun handOverAndLeave(nextHost: String) {
        val current = call ?: return
        api.leave(context, current.id, current.session, nextHost)
        if (call === current) finish(false, RoomExit.LEFT)
    }

    /** Takes the audio back from the app that paused it. */
    fun resume() {
        call?.media?.resume()
    }

    fun play(output: AudioOutput) {
        call?.media?.play(output)
    }

    /** Changes this call at once and is remembered for the next ones. */
    fun process(chosen: VoiceProcessing) {
        processing = chosen
        call?.media?.process(chosen)
        lifetime.launch { preferences.choose(chosen) }
    }

    val session get() = call?.session

    /** Whether the person may talk now. */
    val speaking get() = call?.let { call -> room?.people?.any { it.session == call.session && it.speaker } } == true

    fun microphone(on: Boolean) {
        val current = call ?: return
        if (on && (!connected || !speaking)) return
        if (!on) {
            silence()
        } else {
            try {
                // Promote before awaiting the server. Microphone access must begin while the caller is visible.
                foreground.microphone(token, true)
                capturing = true
            } catch (_: RuntimeException) {
                silence()
                failure = TimelineFailure.Unexpected
                return
            }
        }
        val revision = ++micRevision
        current.scope.launch {
            try {
                current.microphoneChanges.withLock {
                    if (call !== current || revision != micRevision) return@withLock
                    api.mic(current.context, current.id, current.session, on)
                    if (call === current && revision == micRevision && on) {
                        val enabled = current.media.microphone(true)
                        if (call !== current || revision != micRevision) return@withLock
                        if (enabled) {
                            mic = true
                            failure = null
                        } else {
                            silence()
                            failure = TimelineFailure.Unexpected
                            api.mic(current.context, current.id, current.session, false)
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (call === current && revision == micRevision) {
                    silence()
                    failure = (error as? VoiceFailure)?.failure ?: TimelineFailure.Unexpected
                }
            }
        }
    }

    /** Makes the person a speaker and turns the microphone on, or leaves it off without the permission to [record]. */
    internal suspend fun speak(record: Boolean) {
        val current = call ?: return
        val asked = states
        val answer = api.act(current.context, current.id, RoomAction.SPEAK)
        if (call !== current) return
        if (answer != null) take(answer, asked)
        if (!speaking) {
            // A state that overtook the answer can be older than the change: the next one tells it. A later permission
            // of a host must not turn the microphone on, so nothing waits longer.
            val seen = states
            withTimeoutOrNull(STATE_MILLIS) { arrivals.first { it != seen } }
        }
        if (record && call === current && !capturing) microphone(true)
    }

    fun silence() {
        micRevision++
        mic = false
        call?.media?.microphone(false)
        if (capturing) {
            capturing = false
            runCatching { foreground.microphone(token, false) }
        }
    }

    /** Shows the room as an operation answered it, unless a state arrived after the request, at [asked], was sent. */
    internal fun take(answer: Room, asked: Int) {
        val current = call ?: return
        if (states != asked) return
        val spoke = speaking
        room = room?.let(answer::keepingSessions) ?: answer
        if (!connected || speaking == spoke) return
        // The audio lets only a speaker talk, and the next state can take a second.
        if (!speaking) silence()
        current.route(checkNotNull(room))
    }

    /** Tells the audio who is here and who may talk. */
    private fun Call.route(room: Room) {
        val people = room.people
        media.state(
            people.filterNot { it.blocked }.mapNotNull { user -> user.session?.let { it to user.id } }.toMap(),
            people.filter { it.blocked }.map { it.id },
            people.filter { it.speaker && !it.blocked }.map { it.id },
        )
    }

    private fun begin(context: ReaderContext, entry: RoomJoin) {
        room = entry.room
        arrivals.value++
        val current = Call(context, entry)
        call = current
        with(current) {
            media.interrupted { if (call === current && capturing) microphone(false) }
            media.unrecorded {
                if (call === current && capturing) {
                    microphone(false)
                    failure = TimelineFailure.Unexpected
                }
            }
            scope.launch { media.sound.collect { sound = it } }
            media.process(processing)
            media.start(session, entry.grant.json, { recipient, signal ->
                val key = UUID.randomUUID().toString()
                launchSafe {
                    signals.withLock {
                        try {
                            // A signal for someone who left meanwhile is of no use to anyone.
                            retrying({ room?.people?.any { it.session == recipient } == true }, { it.passing }) {
                                api.signal(context, id, signal, key)
                            }
                        } catch (e: VoiceFailure) {
                            // A refused signal is about its recipient alone. The peers negotiate again by themselves.
                            if (e.endsCall) throw e
                        }
                    }
                }
            }, { refresh() }, { if (call === current) fail() })
            schedule(entry.grant)
            launchSafe {
                while (true) {
                    delay(15_000)
                    try {
                        api.heartbeat(context, id, session)
                    } catch (e: VoiceFailure) {
                        if (e.endsCall) throw e
                    }
                }
            }
            // Retries and heartbeats alone cannot confirm room membership.
            waitingForState = launchSafe {
                delay(60_000)
                if (call === current && !connected) fail()
            }
            launchSafe {
                api.stream(context, id, session) { event ->
                    if (call === current) handle(event)
                }
                if (call === current) fail()
            }
        }
    }

    private fun Call.launchSafe(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (call === this@launchSafe) fail()
        }
    }

    private fun fail() {
        finish(true, RoomExit.LOST)
        failure = TimelineFailure.NoAnswer
    }

    /**
     * Runs [request] until it succeeds, with longer and longer pauses after each failure that [again] accepts. A call
     * outlives a network that comes and goes. It gives up once nothing is [wanted] any more.
     */
    private suspend fun <T> retrying(
        wanted: () -> Boolean,
        again: (VoiceFailure) -> Boolean,
        request: suspend () -> T,
    ): T? {
        var pause = 1000L
        while (wanted()) {
            try {
                return request()
            } catch (e: VoiceFailure) {
                if (!again(e)) throw e
                val limit = (e.failure as? TimelineFailure.RateLimited)?.retryAtMillis
                delay(maxOf(pause, limit?.minus(System.currentTimeMillis()) ?: 0L))
                pause = (pause * 2).coerceAtMost(MAX_PAUSE)
            }
        }
        return null
    }

    private fun Call.schedule(grant: RoomGrant) {
        renewal = launchSafe {
            delay((grant.expiresAt - System.currentTimeMillis() - 600_000L).coerceAtLeast(15_000))
            refresh()
        }
    }

    private fun Call.refresh() {
        val active = this
        renewal?.cancel()
        renewal = launchSafe {
            // The old grant still works for minutes, so only an answer that ends the session ends the call.
            val grant = checkNotNull(retrying({ true }, { !it.endsCall }) { api.renew(context, id, session) })
            if (call === active) {
                media.updateGrant(grant.json)
                schedule(grant)
            }
        }
    }

    private fun Call.handle(event: RoomEvent) {
        when (event) {
            is RoomEvent.State -> {
                val people = event.room.people
                val me = people.find { it.session == session && it.id == context.accountId }
                if (me == null) {
                    finish(false, RoomExit.LOST)
                    return
                }
                if (!me.speaker) silence()
                room = event.room
                arrivals.value++
                waitingForState?.cancel()
                waitingForState = null
                connected = true
                interrupted = false
                route(event.room)
                live = if (people.any { it.microphone != null }) {
                    people.filter { it.microphone == true }.map { it.id }.toSet()
                } else {
                    live.intersect(people.filter { it.speaker }.map { it.id }.toSet())
                }
            }

            is RoomEvent.Signal -> media.receive(event.json)

            is RoomEvent.Microphone -> live = if (event.on) live + event.participant else live - event.participant

            is RoomEvent.Reaction -> {
                reactions = reactions + (event.participant to event.emoji)
                reactionTimers.remove(event.participant)?.cancel()
                reactionTimers[event.participant] = scope.launch {
                    delay(4000)
                    reactions = reactions - event.participant
                    reactionTimers.remove(event.participant)
                }
            }

            RoomEvent.Muted -> silence()

            RoomEvent.Interrupted -> interrupted = true

            is RoomEvent.Closed -> finish(false, event.exit)
        }
    }

    /** Leaves at once, whatever the network does, and tells the server in the background. */
    fun hangUp() = finish(true, RoomExit.LEFT)

    internal fun finish(notify: Boolean, exit: RoomExit) {
        if (closed) return
        closed = true
        this.exit = exit
        starting = false
        val old = call
        call = null
        connected = false
        micRevision++
        mic = false
        capturing = false
        live = emptySet()
        reactions = emptyMap()
        lifetime.cancel()
        old?.scope?.cancel()
        try {
            old?.media?.close()
        } finally {
            release(this)
            foreground.stop(token)
        }
        val retiring = old ?: departing
        departing = null
        if (notify && retiring != null) {
            CoroutineScope(Dispatchers.IO).launch {
                withTimeoutOrNull(LEAVE_MILLIS) {
                    try {
                        retrying({ true }, { it.passing }) {
                            api.leave(retiring.context, retiring.id, retiring.session)
                        }
                    } catch (_: VoiceFailure) {
                        // The server ends a silent session by itself.
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_PAUSE = 10_000L
        const val LEAVE_MILLIS = 60_000L
        const val STATE_MILLIS = 5_000L
    }
}

/** The server no longer knows this session or its account. */
private val VoiceFailure.endsCall get() = status == 401 || status == 403 || status == 404

/** The same request can succeed later. */
private val VoiceFailure.passing
    get() = failure == TimelineFailure.NoAnswer || status == 429 || (status ?: 0) >= 500

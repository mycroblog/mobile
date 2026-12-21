package dev.mycroblog.feature.voice.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceMediaFactory
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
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

@Singleton
class ActiveVoice @Inject constructor(
    private val api: VoiceRooms,
    private val factory: VoiceMediaFactory,
    private val accounts: Accounts,
    private val foreground: VoiceForeground,
) {
    var current by mutableStateOf<VoiceSession?>(null)
        private set
    val returnToCall = MutableStateFlow<String?>(null)

    internal fun start(context: ReaderContext, target: String?, create: VoiceSettings?): VoiceSession {
        check(current == null)
        val session = VoiceSession(context, target, api, factory, foreground) { ended ->
            if (current === ended) {
                current = null
                returnToCall.compareAndSet(ended.token, null)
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
    private val release: (VoiceSession) -> Unit,
) {
    // Never expose the server session, account key, or grant through a system intent.
    val token = UUID.randomUUID().toString()
    var target by mutableStateOf(target)
        private set
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var room by mutableStateOf<Room?>(null)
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
            if (state.hostId == context.accountId || starting || closed) return null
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
        live = emptySet()
        reactions = emptyMap()
        failure = null
        target = destination
        room = null
        starting = true
        connect(null, false)
        return true
    }

    internal fun start(accounts: Accounts, create: VoiceSettings?) {
        connect(create, true)
        lifetime.launch {
            accounts.accounts.first { list -> list.none { it.context == context && !it.needsSignIn } }
            finish(false)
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
                finish(true)
                throw e
            } catch (e: Exception) {
                failure = (e as? VoiceFailure)?.failure ?: TimelineFailure.Unexpected
                finish(true)
            } finally {
                starting = false
            }
        }
    }

    suspend fun leave(nextHost: String?) {
        val current = call ?: return
        silence()
        api.leave(context, current.id, current.session, nextHost)
        if (call === current) finish(false)
    }

    val session get() = call?.session

    fun microphone(on: Boolean) {
        val current = call ?: return
        if (on && (!connected || room?.people?.any { it.session == current.session && it.speaker } != true)) return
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

    fun silence() {
        micRevision++
        mic = false
        call?.media?.microphone(false)
        if (capturing) {
            capturing = false
            runCatching { foreground.microphone(token, false) }
        }
    }

    private fun begin(context: ReaderContext, entry: RoomJoin) {
        room = entry.room
        val current = Call(context, entry)
        call = current
        with(current) {
            media.interrupted { if (call === current && capturing) microphone(false) }
            media.start(session, entry.grant.json, { signal ->
                launchSafe {
                    signals.withLock {
                        try {
                            api.signal(context, id, signal)
                        } catch (e: VoiceFailure) {
                            // A signal rejected after its recipient left does not end our session.
                            if (e.status != 422) throw e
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
                        if (e.status in listOf(401, 403, 404)) throw e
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
        finish(true)
        failure = TimelineFailure.NoAnswer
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
            val grant = api.renew(context, id, session)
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
                    finish(false)
                    return
                }
                if (!me.speaker) silence()
                room = event.room
                waitingForState?.cancel()
                waitingForState = null
                connected = true
                media.state(
                    people.filterNot { it.blocked }.mapNotNull { user -> user.session?.let { it to user.id } }.toMap(),
                    people.filter { it.blocked }.map { it.id },
                    people.filter { it.speaker && !it.blocked }.map { it.id },
                )
                live = live.intersect(people.filter { it.speaker }.map { it.id }.toSet())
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

            RoomEvent.Closed -> finish(false)
        }
    }

    fun hangUp() = finish(true)

    internal fun finish(notify: Boolean) {
        if (closed) return
        closed = true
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
                withTimeoutOrNull(5000) {
                    try {
                        api.leave(retiring.context, retiring.id, retiring.session)
                    } catch (_: VoiceFailure) {
                        // A disconnected host gets the server grace period to return.
                    }
                }
            }
        }
    }
}

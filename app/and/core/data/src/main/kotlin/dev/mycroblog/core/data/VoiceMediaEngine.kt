package dev.mycroblog.core.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.VoiceMedia
import dev.mycroblog.core.model.VoiceProcessing
import dev.mycroblog.core.model.VoiceSound
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.AudioProcessingOptions
import org.webrtc.audio.JavaAudioDeviceModule

/** One service-owned room. Only the UI thread changes membership, routing or native peer ownership. */
internal class VoiceMediaEngine(private val context: Context, private val sockets: OkHttpClient) : VoiceMedia {
    private val lease = Any()
    private val main = Handler(Looper.getMainLooper())
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val networks = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    override val sound = MutableStateFlow(VoiceSound())
    private var playback = true
    private var pauseMic: (() -> Unit)? = null
    private var loseMic: (() -> Unit)? = null
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        ).setOnAudioFocusChangeListener({ change ->
            if (active === lease) {
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> playback(true)

                    // The call goes on without sound. Only a passing loss ends by itself; the reader ends another.
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> playback(false)
                }
            }
        }, main).build()

    private fun playback(enabled: Boolean) {
        playback = enabled
        if (!enabled) pauseMic?.invoke()
        peers.values.toList().forEach { it.playback(enabled) }
        sound.update { it.copy(paused = !enabled) }
    }

    override fun resume() {
        if (active === lease && audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playback(true)
        }
    }

    private val route = VoiceRoute(audio, main) { outputs, output ->
        sound.update { it.copy(outputs = outputs, output = output) }
        applyProcessing()
    }
    private var processing = VoiceProcessing()
    private var applied: VoiceProcessing? = null

    override fun process(processing: VoiceProcessing) {
        this.processing = processing
        applyProcessing()
    }

    /** WebRTC passes the options of the track to the effects of the phone, also while it records. */
    private fun applyProcessing() {
        val microphone = track ?: return
        val next = processing.applied(sound.value.output)
        if (applied == next) return
        val result = microphone.setAudioProcessingOptions(
            AudioProcessingOptions(next.reduction, next.reduction, next.automaticVolume, true),
        )
        if (result.isSuccess) applied = next
    }

    override fun play(output: AudioOutput) {
        if (active === lease) route.choose(output)
    }

    override fun interrupted(action: () -> Unit) {
        pauseMic = action
    }

    override fun unrecorded(action: () -> Unit) {
        loseMic = action
    }

    /**
     * WebRTC prepares to record as soon as a speaker's connection is negotiated, with or without the permission, and
     * a preparation that fails once fails for the rest of the call. So it prepares without the microphone, and takes
     * it when the recording starts, which only [microphone] does. Both callbacks run on the thread that records,
     * before its first and after its last sample.
     */
    private val recorder = object : JavaAudioDeviceModule.AudioRecordStateCallback {
        override fun onWebRtcAudioRecordStart() {
            device?.setAudioRecordEnabled(true)
        }

        override fun onWebRtcAudioRecordStop() {
            device?.setAudioRecordEnabled(false)
        }
    }

    /** The recorder tells on its own threads, also after the microphone was turned off. */
    private val errors = object : JavaAudioDeviceModule.AudioRecordErrorCallback {
        override fun onWebRtcAudioRecordInitError(message: String) = lost()

        override fun onWebRtcAudioRecordStartError(
            code: JavaAudioDeviceModule.AudioRecordStartErrorCode,
            message: String,
        ) = lost()

        override fun onWebRtcAudioRecordError(message: String) = lost()

        private fun lost() {
            main.post { if (active === lease && track?.enabled() == true) loseMic?.invoke() }
        }
    }

    private val monitor = object : ConnectivityManager.NetworkCallback() {
        var previous: Network? = null

        override fun onAvailable(network: Network) {
            if (previous != null && previous != network) peers.values.toList().forEach { it.restart() }
            previous = network
        }
    }
    private var previousMode: Int? = null
    private var factory: PeerConnectionFactory? = null

    @Volatile private var device: JavaAudioDeviceModule? = null
    private var source: AudioSource? = null
    private var track: AudioTrack? = null
    private var socket: WebSocket? = null
    private val peers = mutableMapOf<String, VoicePeer>()
    private val early = mutableListOf<MediaSignal>()
    private lateinit var send: (String, String) -> Unit
    private lateinit var renew: () -> Unit
    private var failed: (() -> Unit)? = null
    private lateinit var roster: VoiceRoster
    private var current: MediaGrant? = null

    /** How often in a row the media node was lost, for the pause before the next attempt. */
    private var losses = 0
    private val renewal = Runnable { renew() }
    private val levels = object : Runnable {
        override fun run() {
            measure()
            main.postDelayed(this, LEVEL_MILLIS)
        }
    }

    override fun start(
        session: String,
        grant: String,
        send: (to: String, signal: String) -> Unit,
        renew: () -> Unit,
        failed: () -> Unit,
    ) {
        if (active != null || session.isBlank()) return failed()
        active = lease
        this.send = send
        this.renew = renew
        this.failed = failed
        roster = VoiceRoster(session)
        try {
            check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            previousMode = audio.mode
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            route.open()
            networks.registerDefaultNetworkCallback(monitor, main)
            val device = JavaAudioDeviceModule.builder(context).setAudioRecordErrorCallback(errors)
                .setAudioRecordStateCallback(recorder).createAudioDeviceModule()
            this.device = device
            device.setAudioRecordEnabled(false)
            factory = PeerConnectionFactory.builder().setAudioDeviceModule(device).createPeerConnectionFactory()
            updateGrant(grant)
            main.postDelayed(levels, LEVEL_MILLIS)
        } catch (_: RuntimeException) {
            fail()
        }
    }

    override fun updateGrant(grant: String) {
        if (active !== lease) return
        try {
            val next = voiceJson.decodeFromString<MediaGrant>(grant)
            if (current?.kind != next.kind || next.kind == "sfu") disconnect()
            current = next
            if (next.kind == "sfu") {
                val request = Request.Builder().url(next.socketUrl()).build()
                socket = sockets.newWebSocket(request, Node())
                peers[NODE] = peer(NODE)
                peers[NODE]?.route(roster, track)
            } else {
                peers.values.forEach { it.configure(configuration()) }
                reconcile(roster)
            }
        } catch (_: RuntimeException) {
            fail()
        }
    }

    /** Tells whose voice is heard. A level that arrives after a peer closed counts for nobody. */
    private fun measure() {
        val heard = peers.toMap()
        if (heard.isEmpty()) return talk(emptySet())
        val talking = mutableSetOf<String>()
        var waiting = heard.size
        heard.values.forEach { peer ->
            peer.talking { accounts ->
                main.post {
                    talking += accounts
                    if (--waiting == 0 && active === lease) talk(talking)
                }
            }
        }
    }

    private fun talk(accounts: Set<String>) = sound.update { it.copy(talking = accounts) }

    private fun configuration(): PeerConnection.RTCConfiguration {
        val grant = checkNotNull(current)
        val servers = grant.iceServers.map {
            PeerConnection.IceServer.builder(it.urls)
                .setUsername(it.username.orEmpty()).setPassword(it.credential.orEmpty()).createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            if (grant.relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
    }

    override fun state(sessions: Map<String, String>, blocked: List<String>, speakers: List<String>) {
        if (active !== lease) return
        val old = roster
        roster = VoiceRoster(old.session, sessions, blocked, speakers)
        if (!roster.speaker) microphone(false)
        try {
            reconcile(old)
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun reconcile(old: VoiceRoster) {
        if (current?.kind == "sfu") {
            peers[NODE]?.route(roster, track)
            return
        }
        (peers.keys - roster.remotes.keys).forEach { peers.remove(it)?.close() }
        roster.remotes.keys.forEach { id ->
            val existing = peers[id]
            val peer = existing ?: peer(id).also { peers[id] = it }
            peer.route(roster, track)
            if (existing == null) {
                if (roster.offersTo(id)) peer.offer()
            } else if (old.speaker != roster.speaker) {
                peer.restart()
            }
        }
        early.forEach { peers[it.from]?.receive(it) }
        early.clear()
    }

    override fun receive(signal: String) {
        if (active !== lease || current?.kind != "p2p") return
        val message = runCatching { voiceJson.decodeFromString<MediaSignal>(signal) }.getOrNull() ?: return
        val from = message.from ?: return
        if (from.isEmpty() || message.kind == null) return
        // A signal can race the stream's coalesced state. Keep it for at most one state update.
        val peer = peers[from]
        if (peer != null) {
            peer.receive(message)
        } else if (early.size < 64) {
            early.add(message)
        }
    }

    override fun microphone(enabled: Boolean): Boolean {
        if (active !== lease) return false
        if (!enabled || !playback || !roster.speaker ||
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            muteInput()
            return false
        }
        return try {
            val microphone = track ?: run {
                val rtc = checkNotNull(factory)
                val input = rtc.createAudioSource(MediaConstraints())
                source = input
                rtc.createAudioTrack("mic", input).also {
                    track = it
                    applyProcessing()
                    check(it.setEnabled(false))
                }
            }
            peers.values.forEach { it.startRecording(microphone) }
            check(microphone.setEnabled(true))
            true
        } catch (_: RuntimeException) {
            muteInput()
            if (track == null) releaseMic()
            false
        }
    }

    private fun muteInput() {
        runCatching { track?.setEnabled(false) }
        peers.values.forEach { runCatching { it.stopRecording() } }
    }

    private fun peer(id: String) = VoicePeer(
        checkNotNull(factory),
        configuration(),
        roster,
        id,
        emit = { message ->
            if (id == NODE) {
                if (socket?.send(message) == false) reconnect()
            } else {
                send(id, message)
            }
        },
        connected = {
            if (id == NODE) {
                losses = 0
                sound.update { it.copy(reconnecting = false) }
            }
        },
        failed = ::fail,
    ).also { it.playback(playback) }

    private inner class Node : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            main.post {
                if (socket !== webSocket) return@post
                val message = runCatching { voiceJson.decodeFromString<MediaSignal>(text) }.getOrNull()
                if (message?.v != 1) return@post fail()
                when (message.type) {
                    "migrate" -> reconnect()
                    "error" -> if (message.code == "invalid_ticket") reconnect() else fail()
                    "offer", "candidate" -> peers[NODE]?.receive(message)
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            main.post { if (socket === webSocket) reconnect() }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post { if (socket === webSocket) reconnect() }
        }
    }

    private fun reconnect() {
        disconnect()
        sound.update { it.copy(reconnecting = true) }
        // A node that refuses every socket must not be asked for again and again at once.
        val pause = if (losses == 0) 0L else (1000L shl (losses - 1).coerceAtMost(4))
        losses++
        main.removeCallbacks(renewal)
        main.postDelayed(renewal, pause)
    }

    private fun disconnect() {
        socket?.cancel()
        socket = null
        peers.values.forEach { it.close() }
        peers.clear()
        early.clear()
    }

    private fun releaseMic() {
        track?.dispose()
        track = null
        applied = null
        source?.dispose()
        source = null
    }

    private fun fail() {
        val callback = failed
        close()
        callback?.invoke()
    }

    override fun close() {
        if (active !== lease) return
        active = null
        failed = null
        pauseMic = null
        loseMic = null
        main.removeCallbacks(renewal)
        main.removeCallbacks(levels)
        track?.setEnabled(false)
        disconnect()
        releaseMic()
        factory?.dispose()
        factory = null
        device?.release()
        device = null
        current = null
        runCatching { networks.unregisterNetworkCallback(monitor) }
        route.close()
        previousMode?.let { audio.mode = it }
        previousMode = null
        audio.abandonAudioFocusRequest(focus)
    }

    private companion object {
        var active: Any? = null
        const val NODE = ""
        const val LEVEL_MILLIS = 400L
    }
}

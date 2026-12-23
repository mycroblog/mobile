package dev.mycroblog.core.data

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStats
import org.webrtc.RtpTransceiver
import org.webrtc.RtpTransceiver.RtpTransceiverDirection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** One serialized SDP/ICE exchange, with no calls back into native WebRTC on a signaling callback thread. */
internal class VoicePeer(
    factory: PeerConnectionFactory,
    config: PeerConnection.RTCConfiguration,
    private var roster: VoiceRoster,
    private val remote: String,
    private val emit: (String) -> Unit,
    private val connected: () -> Unit,
    private val failed: () -> Unit,
) : PeerConnection.Observer {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private val operations = Channel<suspend () -> Unit>(128)
    private val node = remote.isEmpty()
    private val initiator = !node && roster.offersTo(remote)
    private val pc = checkNotNull(factory.createPeerConnection(config, this))
    private val pending = mutableListOf<IceCandidate>()
    private val outgoing = mutableListOf<String>()
    private var watchdog: Job? = null
    private var track: AudioTrack? = null
    private var speakers = emptyMap<String, String>()
    private var closed = false

    init {
        pc.setAudioRecording(false)
        if (initiator) {
            pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO)
        }
        scope.launch {
            try {
                for (operation in operations) operation()
            } catch (_: Exception) {
                if (!closed) failed()
            }
        }
        watch()
    }

    private fun enqueue(operation: suspend () -> Unit) {
        if (!closed && operations.trySend(operation).isFailure) failed()
    }

    fun configure(config: PeerConnection.RTCConfiguration) {
        check(pc.setConfiguration(config))
        if (initiator) restart()
    }

    fun playback(enabled: Boolean) {
        if (!closed) pc.setAudioPlayout(enabled)
    }

    fun startRecording(microphone: AudioTrack) {
        if (track !== microphone) route(roster, microphone)
        pc.setAudioRecording(true)
    }

    fun stopRecording() {
        pc.setAudioRecording(false)
    }

    fun route(roster: VoiceRoster, microphone: AudioTrack?) {
        this.roster = roster
        pc.setAudioRecording(microphone?.enabled() == true && roster.speaker)
        val channels = pc.transceivers
        val uplink = if (node) {
            channels.singleOrNull {
                it.mid !in speakers && !it.isStopped
            }
        } else {
            channels.firstOrNull()
        }
        for (channel in channels) {
            if (channel.isStopped) continue
            val sends = channel === uplink && (node || roster.speaker)
            val receives = if (node) roster.audible(speakers[channel.mid]) else roster.hears(remote)
            channel.receiver.track()?.setEnabled(receives)
            check(channel.sender.setTrack(if (sends) microphone else null, false))
            val direction = when {
                !sends -> RtpTransceiverDirection.RECV_ONLY
                node -> RtpTransceiverDirection.SEND_ONLY
                else -> RtpTransceiverDirection.SEND_RECV
            }
            if (direction != channel.direction) check(channel.setDirection(direction))
        }
        track = microphone
    }

    fun restart() {
        if (initiator) {
            offer(restart = true)
        } else {
            send("restart")
            watch()
        }
    }

    private fun watch() {
        watchdog?.cancel()
        watchdog = scope.launch {
            delay(31_000)
            restart()
        }
    }

    fun offer(restart: Boolean = false) {
        enqueue {
            if (restart) pc.restartIce()
            publish(offer = true)
            watch()
        }
    }

    fun receive(message: MediaSignal) {
        enqueue {
            when (if (node) message.type else message.kind) {
                "candidate" -> for (ice in message.ice()) {
                    val value = IceCandidate(ice.sdpMid, ice.sdpMLineIndex ?: 0, ice.candidate)
                    if (pc.remoteDescription !=
                        null
                    ) {
                        pc.addIceCandidate(value)
                    } else if (pending.size < 128) {
                        pending.add(value)
                    }
                }

                "restart" -> if (initiator) offer(restart = true)

                "answer" -> if (initiator && pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                    applyRemote(SessionDescription.Type.ANSWER, message)
                }

                "offer" -> if (!initiator) {
                    if (node) speakers = checkNotNull(message.tracks).associate { it.mid to it.participant }
                    applyRemote(SessionDescription.Type.OFFER, message)
                    publish(offer = false)
                }
            }
        }
    }

    private suspend fun applyRemote(type: SessionDescription.Type, message: MediaSignal) {
        val sdp = checkNotNull(message.sdp)
        check(sdp.lineSequence().filter { it.startsWith("m=") }.all { it.startsWith("m=audio ") })
        set(SessionDescription(type, sdp), local = false)
        route(roster, track)
        pending.forEach { pc.addIceCandidate(it) }
        pending.clear()
        applyBitrate()
        if (pc.iceConnectionState() == PeerConnection.IceConnectionState.CONNECTED ||
            pc.iceConnectionState() == PeerConnection.IceConnectionState.COMPLETED
        ) {
            watchdog?.cancel()
        }
    }

    private suspend fun publish(offer: Boolean) {
        val description = suspendCancellableCoroutine { continuation ->
            val callback = object : DescriptionCallback() {
                override fun onCreateSuccess(description: SessionDescription) = continuation.resume(description)
                override fun onCreateFailure(reason: String) = continuation.resumeWithException(IllegalStateException())
            }
            if (offer) pc.createOffer(callback, MediaConstraints()) else pc.createAnswer(callback, MediaConstraints())
        }
        set(description, local = true)
        applyBitrate()
        send(if (offer) "offer" else "answer", description.description)
    }

    /** A sender has its encodings only once it is negotiated, and a new negotiation may bring new ones. */
    private fun applyBitrate() {
        for (sender in pc.transceivers.filter { !it.isStopped }.map { it.sender }) {
            val parameters = sender.parameters
            val encodings = parameters.encodings.filter { it.maxBitrateBps != BITRATE }
            if (encodings.isEmpty()) continue
            encodings.forEach { it.maxBitrateBps = BITRATE }
            sender.parameters = parameters
        }
    }

    private suspend fun set(description: SessionDescription, local: Boolean): Unit =
        suspendCancellableCoroutine { continuation ->
            val callback = object : DescriptionCallback() {
                override fun onSetSuccess() = continuation.resume(Unit)
                override fun onSetFailure(reason: String) = continuation.resumeWithException(IllegalStateException())
            }
            if (local) pc.setLocalDescription(callback, description) else pc.setRemoteDescription(callback, description)
        }

    private fun send(kind: String, sdp: String? = null, ice: List<String>? = null) {
        val message = if (node) {
            MediaSignal(v = 1, type = kind, sdp = sdp, candidate = ice?.single())
        } else {
            MediaSignal(session = roster.session, to = remote, kind = kind, sdp = sdp, candidates = ice)
        }
        emit(voiceJson.encodeToString(message))
    }

    override fun onIceCandidate(candidate: IceCandidate) {
        scope.launch {
            val raw = voiceJson.encodeToString(MediaCandidate(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex))
            if (node) return@launch send("candidate", ice = listOf(raw))
            if (outgoing.size == 32 || outgoing.sumOf { it.length } + raw.length > 16_384) flush()
            outgoing.add(raw)
            if (outgoing.size == 1) {
                delay(80)
                flush()
            }
        }
    }

    private fun flush() {
        if (outgoing.isNotEmpty()) send("candidate", ice = outgoing)
        outgoing.clear()
    }

    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
        scope.launch {
            when (state) {
                PeerConnection.IceConnectionState.FAILED -> restart()

                PeerConnection.IceConnectionState.DISCONNECTED -> watch()

                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED,
                -> {
                    watchdog?.cancel()
                    connected()
                }

                else -> Unit
            }
        }
    }

    /** Tells, on any thread, the accounts whose voice this connection carries now. */
    fun talking(found: (Set<String>) -> Unit) {
        if (closed) return found(emptySet())
        val accounts = if (node) speakers else mapOf("" to roster.account(remote))
        pc.getStats { report ->
            found(
                report.statsMap.values.filter { it.type == "inbound-rtp" && it.level() > VOICE_LEVEL }
                    .mapNotNull { accounts[if (node) it.members["mid"] else ""] }.toSet(),
            )
        }
    }

    private fun RTCStats.level() = (members["audioLevel"] as? Double) ?: 0.0

    fun close() {
        closed = true
        scope.cancel()
        operations.cancel()
        pc.dispose()
    }

    override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
    override fun onAddStream(stream: MediaStream) = Unit
    override fun onRemoveStream(stream: MediaStream) = Unit
    override fun onDataChannel(channel: DataChannel) = Unit
    override fun onRenegotiationNeeded() = Unit

    private companion object {
        /** Between the noise of a quiet room and speech, on WebRTC's scale from 0 to 1. */
        const val VOICE_LEVEL = 0.02

        /** Bits a second of the microphone. WebRTC's own choice for one channel is half of it. */
        const val BITRATE = 64_000
    }

    private abstract class DescriptionCallback : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onCreateFailure(reason: String) = Unit
        override fun onSetSuccess() = Unit
        override fun onSetFailure(reason: String) = Unit
    }
}

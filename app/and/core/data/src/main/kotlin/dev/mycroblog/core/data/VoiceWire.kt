package dev.mycroblog.core.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal val voiceJson = Json { ignoreUnknownKeys = true }

@Serializable
internal class MediaGrant(
    val kind: String,
    @SerialName("ice_servers") val iceServers: List<Server>,
    @SerialName("relay_only") val relayOnly: Boolean,
    val url: String? = null,
    val token: String? = null,
) {
    @Serializable
    class Server(val urls: List<String>, val username: String? = null, val credential: String? = null)

    init {
        require(kind == "sfu" || kind == "p2p")
        require(iceServers.all { server -> server.urls.isNotEmpty() && server.urls.none { it.isBlank() } })
    }

    // OkHttp represents a secure WebSocket as an HTTPS upgrade. Never add an account bearer.
    fun socketUrl(): HttpUrl {
        require(!token.isNullOrBlank() && url != null && url.startsWith("wss://"))
        val node = ("https://" + url.removePrefix("wss://")).toHttpUrl()
        require(node.username.isEmpty() && node.password.isEmpty() && node.fragment == null)
        return node.newBuilder().setQueryParameter("ticket", token).build()
    }
}

@Serializable
internal class MediaCandidate(val candidate: String, val sdpMid: String? = null, val sdpMLineIndex: Int? = null)

@Serializable
internal class MediaTrack(val mid: String, val participant: String)

/** SFU frames use v/type. Session signals use kind and either from or session/to. */
@Serializable
internal class MediaSignal(
    val from: String? = null,
    val kind: String? = null,
    val v: Int? = null,
    val type: String? = null,
    val code: String? = null,
    val tracks: List<MediaTrack>? = null,
    val sdp: String? = null,
    val candidate: String? = null,
    val candidates: List<String>? = null,
    val session: String? = null,
    val to: String? = null,
) {
    fun ice(): List<MediaCandidate> = (candidates ?: listOfNotNull(candidate))
        .take(32)
        .mapNotNull { raw -> runCatching { voiceJson.decodeFromString<MediaCandidate>(raw) }.getOrNull() }
        .filter {
            it.candidate.startsWith("candidate:") && '\n' !in it.candidate && '\r' !in it.candidate &&
                (it.sdpMLineIndex ?: 0) >= 0
        }
}

internal class VoiceRoster(
    val session: String,
    private val sessions: Map<String, String> = emptyMap(),
    private val blocked: List<String> = emptyList(),
    private val speakers: List<String> = emptyList(),
) {
    val speaker = sessions[session] in speakers
    val remotes = sessions.filter { (id, account) ->
        session in sessions && id != session && account !in blocked && (speaker || account in speakers)
    }

    fun offersTo(remote: String) = session > remote

    fun audible(account: String?) = account in speakers && account !in blocked && account in remotes.values

    fun account(remote: String) = remotes[remote]

    fun hears(remote: String) = audible(remotes[remote])
}

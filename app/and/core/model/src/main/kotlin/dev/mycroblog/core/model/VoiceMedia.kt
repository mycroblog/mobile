package dev.mycroblog.core.model

fun interface VoiceMediaFactory {
    fun create(): VoiceMedia
}

/** Audio for one join on the main thread. Grants, incoming signals and outgoing VoiceSignal bodies are JSON. */
interface VoiceMedia {
    fun start(session: String, grant: String, send: (String) -> Unit, renew: () -> Unit, failed: () -> Unit)

    fun updateGrant(grant: String)

    /** Live sessions (including ours) mapped to account IDs. Both lists contain account IDs. */
    fun state(sessions: Map<String, String>, blocked: List<String>, speakers: List<String>)

    fun receive(signal: String)

    /** Called before audio is suspended for a transient interruption. */
    fun interrupted(action: () -> Unit)

    /** Returns whether capture is active. A refused unmute leaves the call listening. */
    fun microphone(enabled: Boolean): Boolean

    fun close()
}

package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

fun interface VoiceMediaFactory {
    fun create(): VoiceMedia
}

/** Where the sound of a call plays. */
data class AudioOutput(val id: Int, val kind: Kind, val name: String) {
    enum class Kind { BLUETOOTH, WIRED, SPEAKER, EARPIECE, OTHER }
}

/** What the phone does to the voice before it is sent. */
data class VoiceProcessing(
    /** Raises a low voice and lowers a loud one. */
    val automaticVolume: Boolean = true,
    /** Noise and echo are one choice, as iOS reduces them together or not at all. */
    val reduction: Boolean = true,
) {
    /**
     * What applies to a call that plays on [output]. One that plays aloud always reduces the echo: the others would
     * hear themselves, and the person who caused it would not know.
     */
    fun applied(output: AudioOutput?) = copy(reduction = reduction || output.aloud)
}

/** Whether the microphone can hear the call. A speaker or a car over Bluetooth looks like a headset to the app. */
val AudioOutput?.aloud
    get() = this?.kind != AudioOutput.Kind.BLUETOOTH && this?.kind != AudioOutput.Kind.WIRED

/** What the person chose for the calls of this device. */
interface VoicePreferences {
    val processing: Flow<VoiceProcessing>
    suspend fun choose(processing: VoiceProcessing)
}

/** What the audio of a call does by itself or by the system. */
data class VoiceSound(
    /** Another app took the audio: nothing plays until the system or [VoiceMedia.resume] gives it back. */
    val paused: Boolean = false,
    /** The connection to the media node was cut and is made again. */
    val reconnecting: Boolean = false,
    val outputs: List<AudioOutput> = emptyList(),
    val output: AudioOutput? = null,
    /** The accounts whose voice is heard now. */
    val talking: Set<String> = emptySet(),
)

/** Audio for one join on the main thread. Grants, incoming signals and outgoing VoiceSignal bodies are JSON. */
interface VoiceMedia {
    val sound: StateFlow<VoiceSound>

    /** [send] takes the session that a signal is for, and the signal. */
    fun start(
        session: String,
        grant: String,
        send: (to: String, signal: String) -> Unit,
        renew: () -> Unit,
        failed: () -> Unit,
    )

    fun updateGrant(grant: String)

    /** Live sessions (including ours) mapped to account IDs. Both lists contain account IDs. */
    fun state(sessions: Map<String, String>, blocked: List<String>, speakers: List<String>)

    fun receive(signal: String)

    /** Called before audio is suspended for a transient interruption. */
    fun interrupted(action: () -> Unit)

    /** Called when an active capture turns out to record nothing, or stops by an error. */
    fun unrecorded(action: () -> Unit)

    /** Returns whether capture is active. A refused unmute leaves the call listening. */
    fun microphone(enabled: Boolean): Boolean

    /** Takes the person's choice, before the start and during the call. */
    fun process(processing: VoiceProcessing)

    /** Takes the audio back from the app that paused it. */
    fun resume()

    /** Plays through [output] until it is gone. */
    fun play(output: AudioOutput)

    fun close()
}

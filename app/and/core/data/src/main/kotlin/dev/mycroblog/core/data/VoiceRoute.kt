package dev.mycroblog.core.data

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.AudioOutput.Kind

/**
 * Where a call plays. Communication mode alone picks the earpiece, so this picks the headset the person wears, or the
 * speaker without one, and follows the devices as they come and go.
 */
internal class VoiceRoute(
    private val audio: AudioManager,
    private val main: Handler,
    private val changed: (List<AudioOutput>, AudioOutput?) -> Unit,
) {
    private var chosen: AudioOutput? = null
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = select()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = select()
    }

    /** The system changes the device by itself too, such as when a headset leaves. */
    private val current = AudioManager.OnCommunicationDeviceChangedListener { tell() }

    fun open() {
        audio.addOnCommunicationDeviceChangedListener({ main.post(it) }, current)
        audio.registerAudioDeviceCallback(devices, main)
        select()
    }

    fun close() {
        audio.unregisterAudioDeviceCallback(devices)
        runCatching { audio.removeOnCommunicationDeviceChangedListener(current) }
        audio.clearCommunicationDevice()
    }

    fun choose(output: AudioOutput) {
        chosen = output
        select()
    }

    private fun select() {
        val available = audio.availableCommunicationDevices
        val output = preferredOutput(available.map { it.output() }, chosen)
        try {
            available.find { it.id == output?.id }?.let { audio.setCommunicationDevice(it) }
        } catch (_: IllegalArgumentException) {
            // Android 12 and 13 throw for a device that has just left; its removal then selects again.
        }
        tell()
    }

    private fun tell() = changed(
        audio.availableCommunicationDevices.map { it.output() },
        audio.communicationDevice?.output(),
    )
}

/** The person's choice while it is there, then what they wear, then the speaker. */
internal fun preferredOutput(available: List<AudioOutput>, chosen: AudioOutput?): AudioOutput? =
    available.find { it.id == chosen?.id }
        ?: listOf(Kind.BLUETOOTH, Kind.WIRED, Kind.SPEAKER).firstNotNullOfOrNull { kind ->
            available.find { it.kind == kind }
        }

private fun AudioDeviceInfo.output() = AudioOutput(
    id,
    when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEARING_AID,
        -> Kind.BLUETOOTH

        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        -> Kind.WIRED

        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> Kind.SPEAKER

        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> Kind.EARPIECE

        else -> Kind.OTHER
    },
    productName.toString(),
)

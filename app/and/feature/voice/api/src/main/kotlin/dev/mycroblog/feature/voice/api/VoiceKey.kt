package dev.mycroblog.feature.voice.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object VoiceKey : NavKey

@Serializable
data class VoiceRoomKey(val roomId: String) : NavKey

/** The settings of the room [roomId], or of a new one. */
@Serializable
data class VoiceEditorKey(val roomId: String? = null) : NavKey

@Serializable
data class VoiceInvitationsKey(val roomId: String) : NavKey

package dev.mycroblog.feature.voice.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object VoiceKey : NavKey

@Serializable
data class VoiceRoomKey(val roomId: String) : NavKey

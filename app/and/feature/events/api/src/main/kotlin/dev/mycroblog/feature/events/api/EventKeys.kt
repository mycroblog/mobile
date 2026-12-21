package dev.mycroblog.feature.events.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
data object EventsKey : NavKey

@Serializable
data class EventKey(val id: String) : NavKey

@Serializable
data class EventEditorKey(val id: String? = null) : NavKey

@Serializable
data object EventRemindersKey : NavKey

@Serializable
data class EventBoardKey(val id: String) : NavKey

@Serializable
data class EventPostKey(val id: String, val replyId: String? = null) : NavKey

@Serializable
data class EventAttendeesKey(val id: String) : NavKey

@Serializable
data class EventInvitationsKey(val id: String) : NavKey

@Serializable
data class EventDatesKey(val id: String) : NavKey

@Serializable
data class EventVotesKey(val id: String, val candidateId: String) : NavKey

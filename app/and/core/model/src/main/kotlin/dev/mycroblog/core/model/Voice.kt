package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class VoiceSettings(
    val name: String = "",
    val icon: String = "",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val visibility: String = "local",
    val speakers: String = "manual",
    val capacity: Int? = null,
    /** null skips the post. Empty publishes only the link. */
    val post: String? = null,
    val postLanguage: String = "",
)

/** The emoji before a room's name: a Unicode one, or the server's own with its image. */
@Serializable
data class RoomIcon(val name: String, val emoji: CustomEmoji? = null)

data class RoomMember(
    val account: Account,
    val speaker: Boolean,
    val hosting: Boolean,
    val cohost: Boolean,
    val hand: Boolean,
    val blocked: Boolean,
    val session: String?,
    /** Whether the microphone is on, or null where the server does not tell. */
    val microphone: Boolean? = null,
) {
    val id: String get() = account.id
}

data class Room(
    val id: String,
    val settings: VoiceSettings,
    val host: Account,
    val count: Int,
    val people: List<RoomMember>,
    val canSpeak: Boolean,
    val icon: RoomIcon? = null,
) {
    /** This room as an operation answered it, with the sessions that only the states of the stream name. */
    fun keepingSessions(known: Room): Room {
        val sessions = known.people.associate { it.id to it.session }
        return copy(people = people.map { it.copy(session = it.session ?: sessions[it.id]) })
    }
}

/** A room of a list. The history knows only its name and times, and a summary has no numbers. */
@Serializable
data class RoomEntry(
    val id: String,
    val name: String,
    val available: Boolean,
    val icon: RoomIcon? = null,
    val host: Account? = null,
    val count: Int? = null,
    val capacity: Int? = null,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val openedAt: Long? = null,
    val endedAt: Long? = null,
    val endReason: String? = null,
)

/** What the lobby lists: the open rooms, narrowed to a hashtag, or the rooms this account was in. */
data class RoomQuery(val history: Boolean = false, val tag: String = "")

data class RoomPage(val entries: List<RoomEntry>, val next: String?)

/** A room as this account sees it from outside: only its [summary] when it may not enter, or the room has ended. */
data class RoomView(val room: Room?, val summary: RoomEntry? = null)

data class RoomInvitation(val account: Account, val speaker: Boolean)
data class RoomInvitations(val entries: List<RoomInvitation>, val next: String?)
data class RoomGrant(val json: String, val expiresAt: Long)
data class RoomJoin(val room: Room, val session: String, val grant: RoomGrant)

enum class RoomAction {
    SPEAK,
    LISTEN,
    RAISE,
    LOWER,
    HANDOVER,
    GRANT,
    REVOKE,
    DISMISS,
    MUTE,
    KICK,
    COHOST,
    DEMOTE,
    INVITE,
    INVITE_SPEAKER,
    UNINVITE,
    REACT,
    END,
}

/** How a call ended. */
enum class RoomExit {
    /** The person left. */
    LEFT,

    /** The room ended for everyone. */
    ENDED,

    /** The person joined from another device. */
    REPLACED,

    /** A host or co-host removed the person. */
    REMOVED,

    /** The call could not go on. */
    LOST,
}

sealed interface RoomEvent {
    data class State(val room: Room) : RoomEvent
    data class Signal(val json: String) : RoomEvent
    data class Microphone(val participant: String, val on: Boolean) : RoomEvent
    data class Reaction(val participant: String, val emoji: String) : RoomEvent
    data object Muted : RoomEvent

    /** The stream was cut, and opens again by itself. A [State] tells that it is back. */
    data object Interrupted : RoomEvent
    data class Closed(val exit: RoomExit) : RoomEvent
}

class VoiceFailure(val failure: TimelineFailure, val status: Int? = null) : Exception()

interface VoiceRooms {
    /** The rooms as they were read last, or null when they never were. */
    fun list(context: ReaderContext, query: RoomQuery): Flow<RoomPage?>
    suspend fun load(context: ReaderContext, query: RoomQuery, older: Boolean = false)
    fun room(context: ReaderContext, id: String): Flow<RoomView?>
    suspend fun loadRoom(context: ReaderContext, id: String)
    suspend fun open(context: ReaderContext, settings: VoiceSettings): RoomJoin

    /** Sends only the settings that differ from [original], so that a co-host's other changes stay. */
    suspend fun edit(context: ReaderContext, id: String, original: VoiceSettings, settings: VoiceSettings)
    suspend fun join(context: ReaderContext, id: String): RoomJoin
    suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String? = null)
    suspend fun heartbeat(context: ReaderContext, id: String, session: String)
    suspend fun renew(context: ReaderContext, id: String, session: String): RoomGrant
    suspend fun mic(context: ReaderContext, id: String, session: String, on: Boolean)

    /** Sends one signal. The same [key] makes sending it again the same signal to the server. */
    suspend fun signal(context: ReaderContext, id: String, json: String, key: String)
    suspend fun stream(context: ReaderContext, id: String, session: String, emit: suspend (RoomEvent) -> Unit)
    suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String = ""): Room?
    fun invitations(context: ReaderContext, id: String): Flow<RoomInvitations?>
    suspend fun loadInvitations(context: ReaderContext, id: String, older: Boolean = false)
}

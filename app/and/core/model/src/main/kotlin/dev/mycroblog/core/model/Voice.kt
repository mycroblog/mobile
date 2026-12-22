package dev.mycroblog.core.model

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
data class RoomIcon(val name: String, val emoji: CustomEmoji? = null)

data class RoomMember(
    val account: Account,
    val speaker: Boolean,
    val hosting: Boolean,
    val cohost: Boolean,
    val hand: Boolean,
    val blocked: Boolean,
    val session: String?,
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
)

/** A room of a list. The history knows only its name and times, and a summary has no numbers. */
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
data class RoomPage(val entries: List<RoomEntry>, val next: String?)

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
    suspend fun list(context: ReaderContext, history: Boolean, tag: String, cursor: String?): RoomPage
    suspend fun summary(context: ReaderContext, id: String): RoomEntry
    suspend fun room(context: ReaderContext, id: String): Room
    suspend fun open(context: ReaderContext, settings: VoiceSettings): RoomJoin

    /** Sends only the settings that differ from [original], so that a co-host's other changes stay. */
    suspend fun edit(context: ReaderContext, id: String, original: VoiceSettings, settings: VoiceSettings): Room
    suspend fun join(context: ReaderContext, id: String): RoomJoin
    suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String? = null)
    suspend fun heartbeat(context: ReaderContext, id: String, session: String)
    suspend fun renew(context: ReaderContext, id: String, session: String): RoomGrant
    suspend fun mic(context: ReaderContext, id: String, session: String, on: Boolean)

    /** Sends one signal. The same [key] makes sending it again the same signal to the server. */
    suspend fun signal(context: ReaderContext, id: String, json: String, key: String)
    suspend fun stream(context: ReaderContext, id: String, session: String, emit: suspend (RoomEvent) -> Unit)
    suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String = ""): Room?
    suspend fun invitations(context: ReaderContext, id: String, cursor: String?): RoomInvitations
}

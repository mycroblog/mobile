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

data class RoomMember(
    val id: String,
    val handle: String,
    val speaker: Boolean,
    val hosting: Boolean,
    val cohost: Boolean,
    val hand: Boolean,
    val blocked: Boolean,
    val session: String?,
)

data class Room(
    val id: String,
    val settings: VoiceSettings,
    val host: String,
    val count: Int,
    val people: List<RoomMember>,
    val canSpeak: Boolean,
    val hostId: String? = null,
)

data class RoomEntry(
    val id: String,
    val name: String,
    val detail: String,
    val available: Boolean,
    val endedAt: Long? = null,
    val endReason: String? = null,
    val openedAt: Long? = null,
)
data class RoomPage(val entries: List<RoomEntry>, val next: String?)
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

sealed interface RoomEvent {
    data class State(val room: Room) : RoomEvent
    data class Signal(val json: String) : RoomEvent
    data class Microphone(val participant: String, val on: Boolean) : RoomEvent
    data class Reaction(val participant: String, val emoji: String) : RoomEvent
    data object Muted : RoomEvent
    data object Closed : RoomEvent
}

class VoiceFailure(val failure: TimelineFailure, val status: Int? = null) : Exception()

interface VoiceRooms {
    suspend fun list(context: ReaderContext, history: Boolean, tag: String, cursor: String?): RoomPage
    suspend fun summary(context: ReaderContext, id: String): RoomEntry
    suspend fun room(context: ReaderContext, id: String): Room
    suspend fun open(context: ReaderContext, settings: VoiceSettings): RoomJoin
    suspend fun edit(context: ReaderContext, id: String, settings: VoiceSettings): Room
    suspend fun join(context: ReaderContext, id: String): RoomJoin
    suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String? = null)
    suspend fun heartbeat(context: ReaderContext, id: String, session: String)
    suspend fun renew(context: ReaderContext, id: String, session: String): RoomGrant
    suspend fun mic(context: ReaderContext, id: String, session: String, on: Boolean)
    suspend fun signal(context: ReaderContext, id: String, json: String)
    suspend fun stream(context: ReaderContext, id: String, session: String, emit: suspend (RoomEvent) -> Unit)
    suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String = ""): Room?
    suspend fun invitations(context: ReaderContext, id: String, cursor: String?): RoomPage
    suspend fun search(context: ReaderContext, query: String): List<Account>
}

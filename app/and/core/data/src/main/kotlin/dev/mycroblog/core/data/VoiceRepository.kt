package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.VoiceClient
import dev.mycroblog.core.api.models.VoiceGrant
import dev.mycroblog.core.api.models.VoiceHostChoice
import dev.mycroblog.core.api.models.VoiceMic
import dev.mycroblog.core.api.models.VoiceReaction
import dev.mycroblog.core.api.models.VoiceRole
import dev.mycroblog.core.api.models.VoiceRoom
import dev.mycroblog.core.api.models.VoiceRoomIcon
import dev.mycroblog.core.api.models.VoiceRoomInvitationCreate
import dev.mycroblog.core.api.models.VoiceRoomJoin
import dev.mycroblog.core.api.models.VoiceRoomSettings
import dev.mycroblog.core.api.models.VoiceRoomSpeakers
import dev.mycroblog.core.api.models.VoiceRoomSummaryState
import dev.mycroblog.core.api.models.VoiceRoomUpdate
import dev.mycroblog.core.api.models.VoiceRoomVisibility
import dev.mycroblog.core.api.models.VoiceSession
import dev.mycroblog.core.api.models.VoiceSignal
import dev.mycroblog.core.api.models.VoiceStartPost
import dev.mycroblog.core.api.models.VoiceStreamEnd
import dev.mycroblog.core.api.models.VoiceStreamEndReason
import dev.mycroblog.core.api.models.VoiceStreamMic
import dev.mycroblog.core.api.models.VoiceStreamReaction
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomIcon
import dev.mycroblog.core.model.RoomInvitation
import dev.mycroblog.core.model.RoomInvitations
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject

class VoiceRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
) : VoiceRooms {
    private suspend fun client(context: ReaderContext, retry: RetryAfterRecorder = RetryAfterRecorder()): HttpClient =
        authorizedClient(engine, accounts.session(context) ?: throw VoiceFailure(TimelineFailure.Unexpected), retry)

    private suspend fun <T> call(context: ReaderContext, request: suspend VoiceClient.() -> NetworkResult<T>): T {
        val retry = RetryAfterRecorder()
        val result = client(context, retry).use { VoiceClient(it).request() }
        return result.value(retry)
    }

    private fun <T> NetworkResult<T>.value(retry: RetryAfterRecorder): T = when (this) {
        is NetworkResult.Success -> data

        is NetworkResult.Failure -> throw VoiceFailure(
            error.toFailure(retry.value),
            (error as? NetworkError.Http)?.statusCode,
        )
    }

    override suspend fun list(context: ReaderContext, history: Boolean, tag: String, cursor: String?): RoomPage {
        val next = cursor?.let(::queryValue)
        if (history) {
            val page = call(context) { listVoiceHistory(cursor = next) }
            return RoomPage(
                page.items.map {
                    RoomEntry(
                        it.id.toString(),
                        it.name,
                        available = it.endedAt == null,
                        openedAt = it.openedAt.toEpochMilliseconds(),
                        endedAt = it.endedAt?.toEpochMilliseconds(),
                        endReason = it.endReason?.value,
                    )
                },
                page.nextCursor,
            )
        }
        val page =
            call(context) {
                listVoiceRooms(tag = tag.removePrefix("#").takeIf(String::isNotBlank)?.let(::queryValue), cursor = next)
            }
        return RoomPage(
            page.items.map {
                RoomEntry(
                    it.id.toString(),
                    it.name,
                    available = true,
                    icon = it.icon?.model(),
                    host = it.host.toAccount(),
                    count = it.participantsCount,
                    capacity = it.maxParticipants,
                    description = it.description,
                    tags = it.hashtags,
                )
            },
            page.nextCursor,
        )
    }

    override suspend fun invitations(context: ReaderContext, id: String, cursor: String?): RoomInvitations {
        val page = call(context) { listVoiceInvitations(UUID.fromString(id), cursor = cursor?.let(::queryValue)) }
        return RoomInvitations(
            page.items.map { RoomInvitation(it.account.toAccount(), it.role == VoiceRole.SPEAKER) },
            page.nextCursor,
        )
    }

    override suspend fun summary(context: ReaderContext, id: String): RoomEntry {
        val value = call(context) { getVoiceRoomSummary(UUID.fromString(id)) }
        return RoomEntry(
            id,
            value.name.orEmpty(),
            available = value.state == VoiceRoomSummaryState.OPEN,
            icon = value.icon?.model(),
            host = value.host?.toAccount(),
            description = value.description.orEmpty(),
        )
    }

    override suspend fun room(context: ReaderContext, id: String) = call(context) {
        getVoiceRoom(UUID.fromString(id))
    }.model()

    override suspend fun open(context: ReaderContext, settings: VoiceSettings) = with(settings) {
        val config = VoiceRoomSettings(
            name,
            icon,
            description,
            tags,
            VoiceRoomVisibility.valueOf(visibility.uppercase()),
            VoiceRoomSpeakers.valueOf(speakers.uppercase()),
            capacity,
            post?.takeIf { visibility in listOf("local", "followers") }?.let {
                VoiceStartPost(it, postLanguage.trim().takeIf(String::isNotEmpty))
            },
        )
        call(context) { openVoiceRoom(config) }.model()
    }

    override suspend fun edit(context: ReaderContext, id: String, original: VoiceSettings, settings: VoiceSettings) =
        call(context) { updateVoiceRoom(settings.changes(original), UUID.fromString(id), key()) }.model()

    override suspend fun join(context: ReaderContext, id: String) = call(context) {
        joinVoiceRoom(UUID.fromString(id))
    }.model()

    override suspend fun leave(context: ReaderContext, id: String, session: String, nextHost: String?) = call(context) {
        leaveVoiceRoom(
            UUID.fromString(id),
            session = queryValue(session),
            nextHostId = nextHost?.let(UUID::fromString),
            idempotencyKey = key(),
        )
    }

    override suspend fun heartbeat(context: ReaderContext, id: String, session: String) = call(context) {
        sendVoiceHeartbeat(VoiceSession(session), UUID.fromString(id), key())
    }

    override suspend fun renew(context: ReaderContext, id: String, session: String) = call(context) {
        refreshVoiceGrant(VoiceSession(session), UUID.fromString(id))
    }.model()

    override suspend fun mic(context: ReaderContext, id: String, session: String, on: Boolean) = call(context) {
        setVoiceMic(VoiceMic(session, on), UUID.fromString(id), key())
    }

    override suspend fun signal(context: ReaderContext, id: String, json: String, key: String) = call(context) {
        sendVoiceSignal(ApiJson.decodeFromString<VoiceSignal>(json), UUID.fromString(id), key)
    }

    override suspend fun stream(
        context: ReaderContext,
        id: String,
        session: String,
        emit: suspend (RoomEvent) -> Unit,
    ) {
        val path = "/api/v1/voice/rooms/${UUID.fromString(id)}/stream?session=${queryValue(session)}"
        readAccountStream({ client(context) }, path, {}, {}, { emit(RoomEvent.Interrupted) }) { event ->
            voiceEvent(event)?.let { emit(it) }
        }
    }

    override suspend fun act(context: ReaderContext, id: String, action: RoomAction, value: String): Room? {
        val room = UUID.fromString(id)
        fun person() = UUID.fromString(value)
        val result = call<Any>(context) {
            when (action) {
                RoomAction.SPEAK -> becomeVoiceSpeaker(room, key())

                RoomAction.LISTEN -> becomeVoiceListener(room, key())

                RoomAction.RAISE -> raiseVoiceHand(room, key())

                RoomAction.LOWER -> lowerVoiceHand(room, key())

                RoomAction.END -> endVoiceRoom(room, key())

                RoomAction.REACT -> reactInVoiceRoom(VoiceReaction(value), room, key())

                RoomAction.HANDOVER -> handOverVoiceRoom(VoiceHostChoice(person()), room, key())

                RoomAction.GRANT -> grantVoiceSpeaking(room, person(), key())

                RoomAction.REVOKE -> revokeVoiceSpeaking(room, person(), key())

                RoomAction.DISMISS -> dismissVoiceHand(room, person(), key())

                RoomAction.KICK -> removeVoiceParticipant(room, person(), key())

                RoomAction.MUTE -> muteVoiceParticipant(room, person(), key())

                RoomAction.COHOST -> assignVoiceCohost(room, person(), key())

                RoomAction.DEMOTE -> removeVoiceCohost(room, person(), key())

                RoomAction.UNINVITE -> revokeVoiceInvitation(room, person(), key())

                RoomAction.INVITE, RoomAction.INVITE_SPEAKER -> {
                    val role = if (action == RoomAction.INVITE_SPEAKER) VoiceRole.SPEAKER else VoiceRole.LISTENER
                    inviteToVoiceRoom(VoiceRoomInvitationCreate(person(), role), room, key())
                }
            }
        }
        return (result as? VoiceRoom)?.model()
    }

    private fun key() = UUID.randomUUID().toString()
}

internal fun voiceEvent(frame: StreamEvent): RoomEvent? = when (frame.name) {
    "state" -> RoomEvent.State(ApiJson.decodeFromString<VoiceRoom>(frame.data).model())

    "mic" -> ApiJson.decodeFromString<VoiceStreamMic>(frame.data).let { RoomEvent.Microphone(it.participant, it.on) }

    "reaction" -> ApiJson.decodeFromString<VoiceStreamReaction>(frame.data).let {
        RoomEvent.Reaction(it.participant, it.emoji)
    }

    "signal" -> RoomEvent.Signal(frame.data)

    "muted" -> RoomEvent.Muted

    "ended" -> RoomEvent.Closed(RoomExit.ENDED)

    "replaced" -> RoomEvent.Closed(RoomExit.REPLACED)

    "removed" -> RoomEvent.Closed(
        when (runCatching { ApiJson.decodeFromString<VoiceStreamEnd>(frame.data).reason }.getOrNull()) {
            VoiceStreamEndReason.LEFT, VoiceStreamEndReason.MOVED -> RoomExit.LEFT
            VoiceStreamEndReason.DISCONNECTED -> RoomExit.LOST
            VoiceStreamEndReason.ROOM_ENDED -> RoomExit.ENDED
            else -> RoomExit.REMOVED
        },
    )

    else -> null
}

internal fun VoiceSettings.changes(original: VoiceSettings) = VoiceRoomUpdate(
    name = name.takeUnless { it == original.name },
    icon = icon.takeUnless { it == original.icon },
    description = description.takeUnless { it == original.description },
    hashtags = tags.takeUnless { it == original.tags },
    visibility = visibility.takeUnless { it == original.visibility }?.let(VoiceRoomVisibility::fromValue),
    speakers = speakers.takeUnless { it == original.speakers }?.let(VoiceRoomSpeakers::fromValue),
    maxParticipants = capacity.takeUnless { it == original.capacity },
)

private fun VoiceRoomIcon.model() = RoomIcon(name, emoji?.toModel())

private fun VoiceRoom.model() = Room(
    id = id.toString(),
    settings = VoiceSettings(
        name,
        icon?.name.orEmpty(),
        description,
        hashtags,
        visibility.value,
        speakers.value,
        maxParticipants,
    ),
    host = host.toAccount(),
    count = participantsCount,
    people = participants.map {
        RoomMember(
            it.account.toAccount(),
            it.role == VoiceRole.SPEAKER,
            it.hosting,
            it.cohosting,
            it.handRaised,
            it.blocked,
            it.session,
        )
    },
    canSpeak = canSpeak,
    icon = icon?.model(),
)

private fun VoiceRoomJoin.model() = RoomJoin(room.model(), session, grant.model())
private fun VoiceGrant.model() = RoomGrant(ApiJson.encodeToString(this), expiresAt.toEpochMilliseconds())

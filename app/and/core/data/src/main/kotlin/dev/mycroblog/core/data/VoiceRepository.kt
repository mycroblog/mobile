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
import dev.mycroblog.core.api.models.VoiceRoomInvitation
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
import dev.mycroblog.core.data.store.StoreDatabase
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
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.RoomView
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first

class VoiceRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
    database: StoreDatabase,
) : VoiceRooms {
    private val rooms = RoomStore(database.timelines(), accounts)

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

    override fun list(context: ReaderContext, query: RoomQuery) = rooms.list(context, query)

    override suspend fun load(context: ReaderContext, query: RoomQuery, older: Boolean) {
        val before = list(context, query).first()
        val cursor = if (older) before?.next ?: return else null
        val page = page(context, query, cursor?.let(::queryValue))
        val known = before?.entries.orEmpty()
        val overlap = known.indexOfLast { room -> page.entries.any { it.id == room.id } }
        rooms.keep(
            context,
            query,
            when {
                older -> RoomPage(known + page.entries, page.next)
                overlap < 0 || page.next == null -> page
                else -> RoomPage(page.entries + known.drop(overlap + 1), before?.next)
            },
        )
    }

    private suspend fun page(context: ReaderContext, query: RoomQuery, cursor: String?): RoomPage {
        if (query.history) {
            val page = call(context) { listVoiceHistory(cursor = cursor) }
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
        val tag = query.tag.removePrefix("#").takeIf(String::isNotBlank)?.let(::queryValue)
        val page = call(context) { listVoiceRooms(tag = tag, cursor = cursor) }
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

    override fun invitations(context: ReaderContext, id: String) = rooms.invitations(context, id)

    override suspend fun loadInvitations(context: ReaderContext, id: String, older: Boolean) {
        val before = invitations(context, id).first()
        val cursor = if (older) before?.next ?: return else null
        val page = call(context) { listVoiceInvitations(UUID.fromString(id), cursor = cursor?.let(::queryValue)) }
        val entries = page.items.map { it.model() }
        val known = before?.entries.orEmpty().takeIf { older }.orEmpty()
        rooms.keep(context, id, RoomInvitations(known + entries, page.nextCursor))
    }

    override fun room(context: ReaderContext, id: String) = rooms.room(context, id)

    override suspend fun loadRoom(context: ReaderContext, id: String) {
        val room = UUID.fromString(id)
        val view = try {
            RoomView(call(context) { getVoiceRoom(room) }.model())
        } catch (error: VoiceFailure) {
            if (error.status !in HIDDEN) throw error
            val value = call(context) { getVoiceRoomSummary(room) }
            RoomView(
                null,
                RoomEntry(
                    id,
                    value.name.orEmpty(),
                    available = value.state == VoiceRoomSummaryState.OPEN,
                    icon = value.icon?.model(),
                    host = value.host?.toAccount(),
                    description = value.description.orEmpty(),
                ),
            )
        }
        rooms.keep(context, id, view)
    }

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

    override suspend fun edit(context: ReaderContext, id: String, original: VoiceSettings, settings: VoiceSettings) {
        val room = call(context) { updateVoiceRoom(settings.changes(original), UUID.fromString(id), key()) }.model()
        rooms.keep(context, id, RoomView(room))
    }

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
        if (result is VoiceRoomInvitation) rooms.invite(context, id, result.model())
        if (action == RoomAction.UNINVITE) rooms.uninvite(context, id, value)
        return (result as? VoiceRoom)?.model()?.also { rooms.keep(context, id, RoomView(it)) }
    }

    private fun key() = UUID.randomUUID().toString()

    private companion object {
        /** How the server answers for a room that this account may not see, or that has ended. */
        val HIDDEN = listOf(403, 404, 410)
    }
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

private fun VoiceRoomInvitation.model() = RoomInvitation(account.toAccount(), role == VoiceRole.SPEAKER)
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

package dev.mycroblog.core.data

import dev.mycroblog.core.api.ApiJson
import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.NetworkResult
import dev.mycroblog.core.api.client.VoiceClient
import dev.mycroblog.core.api.models.VoiceGrant
import dev.mycroblog.core.api.models.VoiceHostChoice
import dev.mycroblog.core.api.models.VoiceMic
import dev.mycroblog.core.api.models.VoiceReaction
import dev.mycroblog.core.api.models.VoiceRole
import dev.mycroblog.core.api.models.VoiceRoom
import dev.mycroblog.core.api.models.VoiceRoomInvitationCreate
import dev.mycroblog.core.api.models.VoiceRoomJoin
import dev.mycroblog.core.api.models.VoiceRoomSettings
import dev.mycroblog.core.api.models.VoiceRoomSpeakers
import dev.mycroblog.core.api.models.VoiceRoomUpdate
import dev.mycroblog.core.api.models.VoiceRoomVisibility
import dev.mycroblog.core.api.models.VoiceSession
import dev.mycroblog.core.api.models.VoiceSignal
import dev.mycroblog.core.api.models.VoiceStartPost
import dev.mycroblog.core.api.models.VoiceStreamMic
import dev.mycroblog.core.api.models.VoiceStreamReaction
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomEvent
import dev.mycroblog.core.model.RoomGrant
import dev.mycroblog.core.model.RoomJoin
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.delay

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

    override suspend fun search(context: ReaderContext, query: String) = client(context).use {
        AccountsClient(
            it,
        ).searchAccounts(queryValue(query.removePrefix("@"))).value(RetryAfterRecorder()).items.map { user ->
            user.toAccount()
        }
    }

    override suspend fun list(context: ReaderContext, history: Boolean, tag: String, cursor: String?): RoomPage {
        val next = cursor?.let(::queryValue)
        if (history) {
            val page = call(context) { listVoiceHistory(cursor = next) }
            val format = DateFormat.getDateTimeInstance()
            return RoomPage(
                page.items.map {
                    RoomEntry(
                        it.id.toString(),
                        it.name,
                        format.format(Date(it.openedAt.toEpochMilliseconds())),
                        it.endedAt == null,
                        it.endedAt?.toEpochMilliseconds(),
                        it.endReason?.value,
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
                    "@${it.host.acct} · ${it.participantsCount}/${it.maxParticipants}",
                    true,
                )
            },
            page.nextCursor,
        )
    }

    override suspend fun invitations(context: ReaderContext, id: String, cursor: String?): RoomPage {
        val page = call(context) { listVoiceInvitations(UUID.fromString(id), cursor = cursor?.let(::queryValue)) }
        return RoomPage(
            page.items.map {
                RoomEntry(it.account.id.toString(), "@${it.account.acct}", it.role.value, true)
            },
            page.nextCursor,
        )
    }

    override suspend fun summary(context: ReaderContext, id: String): RoomEntry {
        val value = call(context) { getVoiceRoomSummary(UUID.fromString(id)) }
        return RoomEntry(
            id,
            value.name.orEmpty(),
            listOfNotNull(value.host?.let { "@${it.acct}" }, value.description).joinToString(" · "),
            value.state.value == "open",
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
            post.takeIf(String::isNotBlank)?.let {
                VoiceStartPost(it)
            },
        )
        call(context) { openVoiceRoom(config) }.model()
    }

    override suspend fun edit(context: ReaderContext, id: String, settings: VoiceSettings) = with(settings) {
        val config = VoiceRoomUpdate(
            name,
            icon,
            description,
            tags,
            VoiceRoomVisibility.valueOf(visibility.uppercase()),
            VoiceRoomSpeakers.valueOf(speakers.uppercase()),
            capacity,
        )
        call(context) { updateVoiceRoom(config, UUID.fromString(id), key()) }.model()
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

    override suspend fun signal(context: ReaderContext, id: String, json: String) {
        val signal = ApiJson.decodeFromString<VoiceSignal>(json)
        val request = key()
        while (true) {
            try {
                return call(context) { sendVoiceSignal(signal, UUID.fromString(id), request) }
            } catch (e: VoiceFailure) {
                val limited = e.failure as? TimelineFailure.RateLimited ?: throw e
                delay(limited.retryAtMillis?.let { (it - System.currentTimeMillis()).coerceAtLeast(250) } ?: 1000L)
            }
        }
    }

    override suspend fun stream(
        context: ReaderContext,
        id: String,
        session: String,
        emit: suspend (RoomEvent) -> Unit,
    ) {
        val path = "/api/v1/voice/rooms/${UUID.fromString(id)}/stream?session=${queryValue(session)}"
        readAccountStream({ client(context) }, path, {}, {}) { event -> voiceEvent(event)?.let { emit(it) } }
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

    "ended", "replaced", "removed" -> RoomEvent.Closed

    else -> null
}

private fun VoiceRoom.model() = Room(
    id.toString(),
    VoiceSettings(name, icon?.name.orEmpty(), description, hashtags, visibility.value, speakers.value, maxParticipants),
    "@${host.acct}",
    participantsCount,
    participants.map {
        RoomMember(
            it.account.id.toString(),
            "@${it.account.acct}",
            it.role == VoiceRole.SPEAKER,
            it.hosting,
            it.cohosting,
            it.handRaised,
            it.blocked,
            it.session,
        )
    },
    canSpeak,
    host.id.toString(),
)

private fun VoiceRoomJoin.model() = RoomJoin(room.model(), session, grant.model())
private fun VoiceGrant.model() = RoomGrant(ApiJson.encodeToString(this), expiresAt.toEpochMilliseconds())

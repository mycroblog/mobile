package dev.mycroblog.core.data

import dev.mycroblog.core.api.models.Event
import dev.mycroblog.core.api.models.EventAttendeeApproval
import dev.mycroblog.core.api.models.EventBoardWriters
import dev.mycroblog.core.api.models.EventCandidate
import dev.mycroblog.core.api.models.EventCandidateCreate
import dev.mycroblog.core.api.models.EventCreate
import dev.mycroblog.core.api.models.EventPlace
import dev.mycroblog.core.api.models.EventPlaceDisclosure
import dev.mycroblog.core.api.models.EventPlaceKind
import dev.mycroblog.core.api.models.EventUpdate
import dev.mycroblog.core.api.models.EventVisibility
import dev.mycroblog.core.api.models.VoiceRoomSpeakers
import dev.mycroblog.core.model.EventCandidateInfo
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventSettings
import kotlin.time.Instant

internal fun Event.info(): EventInfo {
    val physical = places.find { it.kind == EventPlaceKind.PHYSICAL }
    val link = places.find { it.kind == EventPlaceKind.URL }
    val voice = places.find { it.kind == EventPlaceKind.VOICE }
    val visible = EventPlaces(
        physical?.name.orEmpty(),
        physical?.address.orEmpty(),
        physical?.url.orEmpty(),
        link?.name.orEmpty(),
        link?.url.orEmpty(),
        voice?.speakers?.value,
    )
    return EventInfo(
        id.toString(),
        EventSettings(
            title,
            description,
            timeZone,
            capacity,
            visibility.value,
            placeDisclosure.value,
            boardWriters.value,
            attendeeApproval.value,
            visible,
        ),
        EventDate(startsAt.toEpochMilliseconds(), endsAt.toEpochMilliseconds()),
        state.value,
        goingCount,
        viewer.organizer,
        viewer.coorganizer,
        viewer.approved,
        viewer.invited,
        viewer.answer?.value,
        viewer.board.readable,
        viewer.board.writable,
        hiddenPlaces.map { it.value },
        voice?.roomId,
        voice?.roomUnavailable?.value,
        cancellation?.note,
        cancellation?.reason?.value,
        organizer.id.toString(),
    )
}

internal fun EventCandidate.info() = EventCandidateInfo(
    id.toString(),
    EventDate(startsAt.toEpochMilliseconds(), endsAt.toEpochMilliseconds()),
    yesCount,
    maybeCount,
    noCount,
    vote?.value,
    confirmed,
)

private fun EventPlaces.request() = buildList {
    if (venue.isNotBlank()) add(EventPlace(EventPlaceKind.PHYSICAL, venue, address, map.ifBlank { null }))
    if (link.isNotBlank()) add(EventPlace(EventPlaceKind.URL, linkName, url = link))
    speakers?.let { add(EventPlace(EventPlaceKind.VOICE, speakers = VoiceRoomSpeakers.fromValue(it))) }
}

internal fun EventDate.candidate() =
    EventCandidateCreate(Instant.fromEpochMilliseconds(start), Instant.fromEpochMilliseconds(end))

internal fun EventChange.Create.request(): EventCreate {
    val date = if (poll) null else dates.single().candidate()
    return with(settings) {
        EventCreate(
            title, description,
            EventVisibility.fromValue(
                visibility,
            ),
            timeZone, EventPlaceDisclosure.fromValue(disclosure), capacity,
            EventBoardWriters.fromValue(writers), EventAttendeeApproval.fromValue(approval), places.request(),
            date?.startsAt, date?.endsAt, if (poll) dates.map { it.candidate() } else null,
        )
    }
}

internal fun EventChange.Edit.request(): EventUpdate {
    val old = original.settings
    val changed = date?.takeUnless { original.state == "scheduled" && it == original.date }?.candidate()
    return with(settings) {
        EventUpdate(
            title = title.takeUnless { it == old.title },
            description = description.takeUnless { it == old.description },
            visibility = visibility.takeIf {
                original.organizer && it != old.visibility
            }?.let(EventVisibility::fromValue),
            timeZone = timeZone.takeUnless { it == old.timeZone },
            placeDisclosure = disclosure.takeUnless { it == old.disclosure }?.let(EventPlaceDisclosure::fromValue),
            capacity = capacity.takeUnless { it == old.capacity },
            boardWriters = writers.takeIf {
                original.organizer && it != old.writers
            }?.let(EventBoardWriters::fromValue),
            attendeeApproval = approval.takeUnless { it == old.approval }?.let(EventAttendeeApproval::fromValue),
            places = places.takeUnless { it == old.places }?.request(),
            startsAt = changed?.startsAt,
            endsAt = changed?.endsAt,
        )
    }
}

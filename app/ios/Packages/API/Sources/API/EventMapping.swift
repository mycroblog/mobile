import Domain
import Foundation
import GeneratedAPI

extension EventInfo {
    package init(_ event: Components.Schemas.Event) throws {
        guard let state = EventState(rawValue: event.state.rawValue),
            let audience = EventAudience(rawValue: event.visibility.rawValue),
            let writers = EventWriters(rawValue: event.boardWriters.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        var settings = EventDraft(schedule: .unchanged)
        settings.title = event.title
        settings.details = event.description
        settings.audience = audience
        settings.zone = event.timeZone
        settings.capacity = event.capacity
        settings.writers = writers
        settings.discloseToViewers = event.placeDisclosure == .viewers
        settings.automaticApproval = event.attendeeApproval == .automatic
        settings.places = try event.places.map { place in
            guard let kind = EventPlace.Kind(rawValue: place.kind.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            var result = EventPlace(kind)
            result.name = place.name ?? ""
            result.address = place.address ?? ""
            result.url = place.url ?? ""
            result.speakers = place.speakers.flatMap { EventSpeakerPolicy(rawValue: $0.value1.rawValue) } ?? .manual
            result.roomID = place.roomId?.value1
            result.roomUnavailable = place.roomUnavailable?.value1.rawValue
            return result
        }
        self.init(
            id: event.id, settings: settings, organizer: Account(event.organizer.value1),
            dates: .init(start: event.startsAt, end: event.endsAt), state: state)
        coorganizers = event.coorganizers.map { Account($0) }
        hiddenPlaces = event.hiddenPlaces.compactMap { EventPlace.Kind(rawValue: $0.rawValue) }
        goingCount = event.goingCount
        cancellation = event.cancellation?.note
        cancellationReason = event.cancellation?.reason.rawValue
        organizerAccess = event.viewer.organizer
        coorganizerAccess = event.viewer.coorganizer
        invited = event.viewer.invited
        approved = event.viewer.approved
        answer = event.viewer.answer.flatMap { EventAnswer(rawValue: $0.value1.rawValue) }
        canReadBoard = event.viewer.board.readable
        canWriteBoard = event.viewer.board.writable
    }
}

extension Components.Schemas.EventPlace {
    fileprivate init(_ place: EventPlace) throws {
        guard let kind = Components.Schemas.EventPlaceKind(rawValue: place.kind.rawValue),
            let speakers = Components.Schemas.VoiceRoomSpeakers(rawValue: place.speakers.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        self.init(
            kind: kind, name: place.kind == .voice ? nil : place.name,
            address: place.kind == .physical ? place.address : nil,
            url: place.url.isEmpty || place.kind == .voice ? nil : place.url,
            speakers: place.kind == .voice ? .init(value1: speakers) : nil)
    }
}

extension Components.Schemas.EventCreate {
    package init(_ draft: EventDraft) throws {
        guard let visibility = Components.Schemas.EventVisibility(rawValue: draft.audience.rawValue),
            let writers = Components.Schemas.EventBoardWriters(rawValue: draft.writers.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        self.init(
            title: draft.title, description: draft.details, visibility: .init(value1: visibility), timeZone: draft.zone,
            placeDisclosure: .init(value1: draft.discloseToViewers ? .viewers : .approved), capacity: draft.capacity,
            boardWriters: .init(value1: writers),
            attendeeApproval: .init(value1: draft.automaticApproval ? .automatic : .manual),
            places: try draft.places.map { try .init($0) })
        switch draft.schedule {
        case .fixed(let period):
            startsAt = period.start
            endsAt = period.end
        case .poll(let dates):
            candidates = dates.map { .init(startsAt: $0.start, endsAt: $0.end) }
        case .unchanged: throw TimelineLoadError.invalidAnswer
        }
    }
}

extension Components.Schemas.EventUpdate {
    /// Only what differs from `base`, so that an edit keeps what another organizer changed meanwhile.
    package init(_ draft: EventDraft, base: EventDraft, organizer: Bool) throws {
        self.init()
        if draft.title != base.title { title = draft.title }
        if draft.details != base.details { description = draft.details }
        if draft.zone != base.zone { timeZone = draft.zone }
        if draft.discloseToViewers != base.discloseToViewers {
            placeDisclosure = draft.discloseToViewers ? .viewers : .approved
        }
        if draft.automaticApproval != base.automaticApproval {
            attendeeApproval = draft.automaticApproval ? .automatic : .manual
        }
        if draft.capacity != base.capacity { capacity = draft.capacity }
        if draft.places != base.places { places = try draft.places.map { try .init($0) } }
        if organizer, draft.audience != base.audience {
            guard let value = Components.Schemas.EventVisibility(rawValue: draft.audience.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            visibility = value
        }
        if organizer, draft.writers != base.writers {
            guard let value = Components.Schemas.EventBoardWriters(rawValue: draft.writers.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            boardWriters = .init(value1: value)
        }
        if case .fixed(let period) = draft.schedule {
            startsAt = period.start
            endsAt = period.end
        }
    }
}

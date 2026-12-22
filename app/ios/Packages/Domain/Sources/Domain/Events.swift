import Foundation

public enum EventAudience: String, CaseIterable, Codable, Sendable {
    case `public`, followers, following, mutuals, invited
}

public enum EventWriters: String, CaseIterable, Codable, Sendable {
    case organizer, coorganizers, readers
}

public enum EventSpeakerPolicy: String, CaseIterable, Codable, Sendable {
    case everyone, followers, following, mutuals, manual
}

public enum EventAnswer: String, CaseIterable, Codable, Sendable {
    case going, maybe, declined
}

public enum EventVote: String, CaseIterable, Codable, Sendable {
    case yes, maybe, no
}

public enum EventState: String, Codable, Sendable {
    case unscheduled, scheduled, canceled
}

public struct EventPlace: Sendable, Hashable, Codable, Identifiable {
    public enum Kind: String, CaseIterable, Codable, Sendable { case physical, url, voice }
    public var id: Kind { kind }
    public var kind: Kind
    public var name = ""
    public var address = ""
    public var url = ""
    public var speakers = EventSpeakerPolicy.manual
    public var roomID: String?
    public var roomUnavailable: String?

    public init(_ kind: Kind) { self.kind = kind }

    public var link: URL? {
        guard url.count <= 2000, let link = URL(string: url), link.host()?.isEmpty == false, link.user == nil,
            let scheme = link.scheme?.lowercased(), ["http", "https"].contains(scheme)
        else { return nil }
        return link
    }

    public var isValid: Bool {
        if kind == .voice { return true }
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
            name.count <= 100, !name.contains(where: \.isNewline)
        else { return false }
        if kind == .url { return link != nil }
        return (url.isEmpty || link != nil) && !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && address.count <= 500
    }
}

public struct EventTime: Sendable, Hashable, Codable {
    public var start: Date
    public var end: Date

    public init(start: Date, end: Date? = nil) {
        self.start = start
        self.end = end ?? start.addingTimeInterval(3600)
    }

    public func isValid(at now: Date) -> Bool {
        start > now && start.timeIntervalSince(now) <= 366 * 86400 && end > start
            && end.timeIntervalSince(start) <= 7 * 86400
    }
}

public struct EventDraft: Sendable, Hashable, Codable {
    public enum Schedule: Sendable, Hashable, Codable {
        case fixed(EventTime)
        case poll([EventTime])
        case unchanged
    }

    public var title = ""
    public var details = ""

    /// Event descriptions are plain text, not Markdown. Preserve the text and only decorate web URLs.
    public var linkedDescription: AttributedString {
        var result = AttributedString()
        var offset = details.startIndex
        for match in details.matches(of: #/(?i:https?)://[^\s<>"“”]+/#) {
            var piece = match.output[...]
            while let last = piece.last, ".,;:!?)]}。、！？」".contains(last) { piece.removeLast() }
            var place = EventPlace(.url)
            place.url = String(piece)
            guard let link = place.link else { continue }
            result.append(AttributedString(details[offset..<match.range.lowerBound]))
            var segment = AttributedString(piece)
            segment.link = link
            result.append(segment)
            offset = piece.endIndex
        }
        result.append(AttributedString(details[offset...]))
        return result
    }
    public var audience = EventAudience.public
    public var zone = TimeZone.current.identifier
    public var discloseToViewers = false
    public var automaticApproval = false
    public var capacity = 0
    public var writers = EventWriters.coorganizers
    public var places = [EventPlace]()
    public var schedule: Schedule

    public init(schedule: Schedule) { self.schedule = schedule }

    public func isValid(editing: Bool, at now: Date = .now) -> Bool {
        guard !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
            title.count <= 100, !title.contains(where: \.isNewline), details.count <= 3000,
            TimeZone(identifier: zone) != nil, (0...10000).contains(capacity),
            Set(places.map(\.kind)).count == places.count, places.allSatisfy(\.isValid)
        else { return false }
        switch schedule {
        case .unchanged: return editing
        case .fixed(let time): return time.isValid(at: now)
        case .poll(let dates):
            return !editing && (1...20).contains(dates.count) && Set(dates).count == dates.count
                && dates.allSatisfy { $0.isValid(at: now) }
        }
    }
}

public struct EventInfo: Sendable, Hashable, Identifiable, Codable {
    public let id: String
    public var settings: EventDraft
    public let organizer: Account
    public var coorganizers = [Account]()
    public let dates: EventTime
    public let state: EventState
    public var goingCount = 0
    public var hiddenPlaces = [EventPlace.Kind]()
    public var cancellation: String?
    public var cancellationReason: String?
    public var organizerAccess = false
    public var coorganizerAccess = false
    public var invited = false
    public var approved = false
    public var answer: EventAnswer?
    public var canReadBoard = false
    public var canWriteBoard = false

    public init(id: String, settings: EventDraft, organizer: Account, dates: EventTime, state: EventState) {
        self.id = id
        self.settings = settings
        self.organizer = organizer
        self.dates = dates
        self.state = state
    }

    public var manages: Bool { organizerAccess || coorganizerAccess }
    public var editable: Bool { manages && state != .canceled }
    public var hasDate: Bool { state != .unscheduled }
    public var canAnswer: Bool { state == .scheduled && dates.start > .now }
}

public struct EventCandidate: Sendable, Hashable, Identifiable {
    public let id: String
    public let dates: EventTime
    public let yes: Int
    public let maybe: Int
    public let no: Int
    public let vote: EventVote?
    public let confirmed: Bool

    public init(id: String, dates: EventTime, yes: Int, maybe: Int, no: Int, vote: EventVote?, confirmed: Bool) {
        self.id = id
        self.dates = dates
        self.yes = yes
        self.maybe = maybe
        self.no = no
        self.vote = vote
        self.confirmed = confirmed
    }
}

public struct EventPerson: Sendable, Identifiable, Hashable {
    public var id: String { account.id }
    public let account: Account
    public var answer: EventAnswer?
    public var approved: Bool
    public var organizes: Bool
    public var vote: EventVote?
    public var invitedAt: Date?

    public init(
        _ account: Account, answer: EventAnswer? = nil, approved: Bool = false, organizes: Bool = false,
        vote: EventVote? = nil, invitedAt: Date? = nil
    ) {
        self.account = account
        self.answer = answer
        self.approved = approved
        self.organizes = organizes
        self.vote = vote
        self.invitedAt = invitedAt
    }
}

public struct ItemsPage<Item: Sendable>: Sendable {
    public let items: [Item]
    public let cursor: String?

    public init(_ items: [Item], cursor: String? = nil) {
        self.items = items
        self.cursor = cursor
    }
}

public enum EventPeople: Sendable, Hashable {
    case attendees, invitations
    case ballots(candidate: String, filter: EventVote?)
}

public enum EventMutation: Sendable, Hashable {
    /// Changes what differs from `base`; the audience and the board writers belong to the organizer.
    case edit(EventDraft, base: EventDraft, organizer: Bool)
    case cancel(String)
    case answer(EventAnswer)
    case coorganizer(String, enabled: Bool)
    case approval(String, enabled: Bool)
    case invite(String)
    case revoke(String)
    case add(EventTime)
    case withdraw(String)
    case vote(String, EventVote)
    case confirm(String)
}

public struct EventReminders: Sendable, Hashable {
    public var minutes: [Int]
    public var defaults: Bool

    public init(minutes: [Int] = [1440, 60], defaults: Bool = true) {
        self.minutes = minutes
        self.defaults = defaults
    }

    public var isValid: Bool {
        defaults
            || (minutes.count <= 3 && Set(minutes).count == minutes.count
                && minutes.allSatisfy { (5...10080).contains($0) })
    }
}

public struct DraftPollSettings: Sendable, Codable, Hashable {
    public var options = ["", ""]
    public var expiresIn = 86400
    public var multiple = false
    public var hideTotals = false

    public init() {}

    public var isValid: Bool {
        let choices = options.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        return (2...4).contains(choices.count) && Set(choices).count == choices.count
            && choices.allSatisfy { (1...50).contains($0.count) } && (300...2_592_000).contains(expiresIn)
    }
}

public protocol EventService: Sendable {
    /// The events that have not ended, or with `ended` those that have, the latest first.
    func events(organizer: String?, ended: Bool, cursor: String?) async throws -> ItemsPage<EventInfo>
    func event(_ id: String) async throws -> EventInfo
    func createEvent(_ draft: EventDraft, key: String) async throws -> EventInfo
    func changeEvent(_ id: String, _ action: EventMutation, key: String) async throws -> EventInfo?
    func calendarFile(_ id: String) async throws -> Data
    func eventPeople(_ id: String, list: EventPeople, cursor: String?) async throws -> ItemsPage<EventPerson>
    func candidates(_ id: String) async throws -> [EventCandidate]
    func board(_ id: String, cursor: String?) async throws -> PostPage
    func reminders(_ value: EventReminders?) async throws -> EventReminders
    func searchInvitees(_ text: String) async throws -> [Account]
}

public protocol EventAccounts: Sendable {
    func eventService(for account: SignedInAccount) -> (any EventService)?
}

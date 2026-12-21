import Foundation

public struct RoomOptions: Hashable, Sendable {
    public var name = ""
    public var icon = ""
    public var description = ""
    public var tags = ""
    public var visibility = "local"
    public var speakers = "manual"
    public var capacity: Int?
    /// nil skips the post, an empty string creates a post containing just the room link.
    public var post: String?
    public var postLanguage = ""
    public var allowsPost: Bool { ["local", "followers"].contains(visibility) }
    public init() {}
}

public struct RoomMember: Identifiable, Sendable, Hashable {
    public let id: String
    public let handle: String
    public let speaker: Bool
    public let host: Bool
    public let cohost: Bool
    public let hand: Bool
    public let blocked: Bool
    public let session: String?

    public init(
        id: String, handle: String, speaker: Bool, host: Bool, cohost: Bool, hand: Bool, blocked: Bool, session: String?
    ) {
        self.id = id
        self.handle = handle
        self.speaker = speaker
        self.host = host
        self.cohost = cohost
        self.hand = hand
        self.blocked = blocked
        self.session = session
    }
}

public struct RoomInfo: Identifiable, Sendable, Hashable {
    public let id: String
    public let options: RoomOptions
    public let host: String
    public let count: Int
    public let people: [RoomMember]
    public let canSpeak: Bool
    public let hostID: String?

    public init(
        id: String, options: RoomOptions, host: String, count: Int, people: [RoomMember], canSpeak: Bool,
        hostID: String? = nil
    ) {
        self.id = id
        self.options = options
        self.host = host
        self.count = count
        self.people = people
        self.canSpeak = canSpeak
        self.hostID = hostID
    }
}

public struct RoomPage: Sendable {
    public struct Entry: Identifiable, Sendable {
        public let id: String
        public let title: String
        public let subtitle: String
        public let available: Bool
        public let openedAt: Date?
        public let endedAt: Date?
        public let endReason: String?

        public init(
            id: String, title: String, subtitle: String, available: Bool = true, openedAt: Date? = nil,
            endedAt: Date? = nil,
            endReason: String? = nil
        ) {
            self.openedAt = openedAt
            self.endedAt = endedAt
            self.endReason = endReason
            self.id = id
            self.title = title
            self.subtitle = subtitle
            self.available = available
        }
    }
    public var entries: [Entry]
    public let cursor: String?
    public init(_ entries: [Entry] = [], cursor: String? = nil) {
        self.entries = entries
        self.cursor = cursor
    }
}

public struct RoomGrant: Sendable {
    public let json: String
    public let expiry: Date
    public init(json: String, expiry: Date) {
        self.json = json
        self.expiry = expiry
    }
}

public struct RoomJoin: Sendable {
    public let room: RoomInfo
    public let session: String
    public let grant: RoomGrant
    public init(room: RoomInfo, session: String, grant: RoomGrant) {
        self.room = room
        self.session = session
        self.grant = grant
    }
}

public enum VoiceCommand: Sendable {
    case speak, listen, raiseHand, lowerHand, end
    case promote(String)
    case demote(String)
    case handover(String)
    case grant(String)
    case revoke(String)
    case mute(String)
    case remove(String)
    case dismissHand(String)
    case invite(String, speaker: Bool)
    case uninvite(String)
    case react(String)
}

public enum VoiceEvent: Sendable {
    case state(RoomInfo)
    case signal(String)
    case mic(String, Bool)
    case reaction(String, String)
    case muted, closed
}

public protocol VoiceService: ServerEmojiSource {
    func rooms(history: Bool, tag: String, cursor: String?) async throws -> RoomPage
    func invitations(_ id: String, cursor: String?) async throws -> RoomPage
    func roomSummary(_ id: String) async throws -> RoomPage.Entry
    func room(_ id: String) async throws -> RoomInfo
    func startRoom(_ options: RoomOptions) async throws -> RoomJoin
    func editRoom(_ id: String, options: RoomOptions) async throws -> RoomInfo
    func joinRoom(_ id: String) async throws -> RoomJoin
    func leaveRoom(_ id: String, session: String, next: String?) async throws
    func heartbeat(_ id: String, session: String) async throws
    func renewGrant(_ id: String, session: String) async throws -> RoomGrant
    func mic(_ id: String, session: String, on: Bool) async throws
    func signal(_ id: String, json: String) async throws
    func voiceStream(_ id: String, session: String, receive: @escaping @Sendable (VoiceEvent) async throws -> Void)
        async throws
    func perform(_ command: VoiceCommand, in id: String) async throws -> RoomInfo?
}

public protocol VoiceAccounts: Sendable {
    func voiceService(for account: SignedInAccount) -> (any VoiceService)?
}

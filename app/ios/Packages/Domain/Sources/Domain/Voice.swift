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

    /// A new room of `account`, whose post takes the language of its other new posts.
    public init(startedBy account: SignedInAccount) {
        postLanguage = LanguageNames.forNewPosts(account.postingDefaults?.language)
    }
}

public struct RoomMember: Identifiable, Sendable, Hashable {
    public var id: String { account.id }
    public let account: Account
    public let speaker: Bool
    public let host: Bool
    public let cohost: Bool
    public let hand: Bool
    public let blocked: Bool
    public let session: String?
    /// Whether the microphone is on, or nil where the server does not tell.
    public let microphone: Bool?

    public init(
        account: Account, speaker: Bool, host: Bool = false, cohost: Bool = false, hand: Bool = false,
        blocked: Bool = false, session: String? = nil, microphone: Bool? = nil
    ) {
        self.account = account
        self.speaker = speaker
        self.host = host
        self.cohost = cohost
        self.hand = hand
        self.blocked = blocked
        self.session = session
        self.microphone = microphone
    }
}

public struct RoomInfo: Identifiable, Sendable, Hashable {
    public let id: String
    public let options: RoomOptions
    /// The emoji before the name, empty when the room has none.
    public let icon: [ContentRun]
    public let host: Account
    public let count: Int
    public let people: [RoomMember]
    public let canSpeak: Bool

    public init(
        id: String, options: RoomOptions, icon: [ContentRun] = [], host: Account, count: Int, people: [RoomMember],
        canSpeak: Bool
    ) {
        self.id = id
        self.options = options
        self.icon = icon
        self.host = host
        self.count = count
        self.people = people
        self.canSpeak = canSpeak
    }

    /// This room as an operation answered it, with the sessions that only the states of the stream name.
    public func keepingSessions(of known: RoomInfo) -> RoomInfo {
        let sessions = known.people.reduce(into: [:]) { $0[$1.id] = $1.session }
        return RoomInfo(
            id: id, options: options, icon: icon, host: host, count: count,
            people: people.map {
                RoomMember(
                    account: $0.account, speaker: $0.speaker, host: $0.host, cohost: $0.cohost, hand: $0.hand,
                    blocked: $0.blocked, session: $0.session ?? sessions[$0.id], microphone: $0.microphone)
            }, canSpeak: canSpeak)
    }
}

/// A room as a list or its summary tells of it. History has no host or counts, since every room in it is one's own.
public struct RoomEntry: Identifiable, Sendable, Hashable, Codable {
    public let id: String
    public let name: String
    public var icon: [ContentRun] = []
    public var description = ""
    public var hashtags: [String] = []
    public var host: Account?
    public var count: Int?
    public var capacity: Int?
    public var open: Bool
    public var openedAt: Date?
    public var endedAt: Date?
    public var endReason: String?

    public init(id: String, name: String, open: Bool) {
        self.id = id
        self.name = name
        self.open = open
    }
}

public struct RoomInvitation: Identifiable, Sendable, Hashable {
    public var id: String { account.id }
    public let account: Account
    public let speaker: Bool

    public init(account: Account, speaker: Bool) {
        self.account = account
        self.speaker = speaker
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
    case muted
    case closed(RoomClosure)
    /// The stream was lost and is being opened again. The next state tells that it is back.
    case interrupted
}

/// Why the server ended one's session in a room.
public enum RoomClosure: Sendable, Hashable {
    /// The room ended for everyone.
    case ended
    /// A host or a moderator removed one, or one's session was let go.
    case removed
    /// One joined from another device.
    case replaced
}

public protocol VoiceService: ServerEmojiSource {
    func rooms(history: Bool, tag: String, cursor: String?) async throws -> ItemsPage<RoomEntry>
    func invitations(_ id: String, cursor: String?) async throws -> ItemsPage<RoomInvitation>
    func roomSummary(_ id: String) async throws -> RoomEntry
    func room(_ id: String) async throws -> RoomInfo
    func startRoom(_ options: RoomOptions) async throws -> RoomJoin
    func editRoom(_ id: String, options: RoomOptions) async throws -> RoomInfo
    func joinRoom(_ id: String) async throws -> RoomJoin
    func leaveRoom(_ id: String, session: String, next: String?) async throws
    func heartbeat(_ id: String, session: String) async throws
    func renewGrant(_ id: String, session: String) async throws -> RoomGrant
    func mic(_ id: String, session: String, on: Bool) async throws
    /// `key` stays the same when the same signal is sent again.
    func signal(_ id: String, json: String, key: String) async throws
    func voiceStream(_ id: String, session: String, receive: @escaping @Sendable (VoiceEvent) async throws -> Void)
        async throws
    func perform(_ command: VoiceCommand, in id: String) async throws -> RoomInfo?
}

public protocol VoiceAccounts: Sendable {
    func voiceService(for account: SignedInAccount) -> (any VoiceService)?
}

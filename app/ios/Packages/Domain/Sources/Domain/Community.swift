import Foundation

public struct AccountList: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let count: Int

    public init(id: String, name: String, count: Int) {
        self.id = id
        self.name = name
        self.count = count
    }
}

public struct FollowedTag: Codable, Equatable, Sendable, Identifiable {
    public let name: String
    public var id: String { name }

    public init(name: String) { self.name = name }
}

public struct ServerAnnouncement: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let title: String
    public let content: [ContentBlock]
    public let published: Date
    public var ended = false
    public var endsAt: Date?
    public var revised: Date?
    public let read: Bool

    public init(id: String, title: String, content: [ContentBlock], published: Date, read: Bool) {
        self.id = id
        self.title = title
        self.content = content
        self.published = published
        self.read = read
    }
}

public struct KeywordRule: Codable, Sendable, Identifiable, Hashable {
    public enum Context: String, Codable, Sendable, CaseIterable { case home, notifications, `public`, thread, account }
    public struct Word: Codable, Sendable, Hashable, Identifiable {
        public let id: UUID
        public var text: String
        public var whole: Bool

        public init(text: String = "", whole: Bool = false) {
            id = UUID()
            self.text = text
            self.whole = whole
        }
    }

    public let id: String
    public var title = ""
    public var hide = false
    public var contexts = Set(Context.allCases)
    public var words = [Word()]
    public var expires: Date?

    public init(id: String = "") { self.id = id }

    public var valid: Bool {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let phrases = words.map {
            $0.text.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCompatibilityMapping
                .lowercased()
        }
        return (1...50).contains(name.count) && name.rangeOfCharacter(from: .controlCharacters) == nil
            && !contexts.isEmpty && (1...100).contains(words.count) && Set(phrases).count == words.count
            && !phrases.contains(where: \.isEmpty)
    }
}

public enum AccountRequestKind: Sendable, Hashable, Codable {
    case notifications
    case interaction(String?)
}

public struct AccountRequest: Codable, Equatable, Sendable, Identifiable {
    /// The post stays out of the record: a post has one record in the store, which its own changes reach.
    private enum CodingKeys: String, CodingKey { case id, account, kind, count, original, postID }

    public let id: String
    public let account: Account
    public let kind: String
    public let count: Int64?
    public let original: String?
    public let postID: String?
    public var post: TimelineItem?

    public init(
        id: String, account: Account, kind: String, count: Int64? = nil, original: String? = nil, post: TimelineItem?
    ) {
        self.id = id
        self.account = account
        self.kind = kind
        self.count = count
        self.original = original
        self.postID = post?.post.id
        self.post = post
    }
}

public struct FiledReport: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let account: Account?
    public let category: String
    public let comment: String
    public let state: String
    public let filed: Date
    public let statuses: [String]
    public let room: String?
    public let event: String?

    public init(
        id: String, account: Account?, category: String, comment: String, state: String,
        filed: Date, statuses: [String], room: String?, event: String?
    ) {
        self.id = id
        self.account = account
        self.category = category
        self.comment = comment
        self.state = state
        self.filed = filed
        self.statuses = statuses
        self.room = room
        self.event = event
    }
}

public enum CommunityAction: Sendable {
    case followRequest(String, accept: Bool)
    case request(AccountRequestKind, String, accept: Bool)
    case tag(String, follow: Bool)
    case saveList(id: String?, name: String)
    case deleteList(String)
    case member(list: String, account: String, add: Bool)
    case markAnnouncementRead(String)
    case saveFilter(KeywordRule)
    case deleteFilter(String)
}

public protocol CommunityService: Sendable {
    func notificationRequestSummary() async throws -> (accounts: Int64, notifications: Int64)
    func notificationRequest(_ id: String) async throws -> AccountRequest
    func requestedNotifications(_ id: String, cursor: String?) async throws -> ItemsPage<NotificationItem>
    func memberships(account: String) async throws -> [AccountList]
    func listInfo(_ id: String) async throws -> AccountList
    func tagInfo(_ name: String) async throws -> TagInfo
    func showBoosts(_ show: Bool, by account: String) async throws -> Relationship
    func announcement(_ id: String) async throws -> ServerAnnouncement
    func announcementHistory(cursor: String?) async throws -> ItemsPage<ServerAnnouncement>
    func lists() async throws -> [AccountList]
    func followedTags() async throws -> [FollowedTag]
    func filters() async throws -> [KeywordRule]
    func announcements() async throws -> [ServerAnnouncement]
    func requests(_ kind: AccountRequestKind, cursor: String?) async throws -> ItemsPage<AccountRequest>
    func reports(cursor: String?) async throws -> ItemsPage<FiledReport>
    func updateCommunity(_ action: CommunityAction, key: String) async throws
}

public struct TagInfo: Sendable {
    public let name: String
    public let url: URL?
    public let following: Bool

    public init(name: String, url: URL?, following: Bool) {
        self.name = name
        self.url = url
        self.following = following
    }
}

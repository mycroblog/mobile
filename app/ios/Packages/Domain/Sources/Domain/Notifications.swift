import Foundation

/// The actor and status come from the same account and post records the timelines and threads read.
public struct NotificationItem: Sendable, Hashable, Identifiable {
    public var id: String
    public var kind: String
    public var createdAt: Date
    public var isRead: Bool
    public var account: Account?
    public var status: TimelineItem?
    public var eventID: String?
    public var voiceRoomID: String?
    public var details: NotificationDetails
    public var reaction: PostReaction? { details.reaction }

    public init(
        id: String, kind: String, createdAt: Date, isRead: Bool, account: Account? = nil, status: TimelineItem? = nil,
        eventID: String? = nil, voiceRoomID: String? = nil, details: NotificationDetails = .init()
    ) {
        self.id = id
        self.kind = kind
        self.createdAt = createdAt
        self.isRead = isRead
        self.account = account
        self.status = status
        self.eventID = eventID
        self.voiceRoomID = voiceRoomID
        self.details = details
    }
}

/// The server counts unread notifications across all pages, including those the reader has never loaded.
public struct NotificationSnapshot: Sendable, Hashable {
    public var items: [NotificationItem]
    public var unreadCount: Int
    public var hasOlder: Bool
    public var wasLoaded: Bool

    public init(items: [NotificationItem], unreadCount: Int, hasOlder: Bool, wasLoaded: Bool) {
        self.items = items
        self.unreadCount = unreadCount
        self.hasOlder = hasOlder
        self.wasLoaded = wasLoaded
    }

    public static let empty = NotificationSnapshot(items: [], unreadCount: 0, hasOlder: false, wasLoaded: false)
}

/// Optional parts of a notification that do not live in a shared post or account record.
public struct NotificationDetails: Codable, Hashable, Sendable {
    public var interactionID: String?
    public var movedTo: String?
    public var draftID: String?
    public var announcementID: String?
    public var announcement: [ContentBlock]?
    public var subject: String?
    public var reaction: PostReaction?
    public var reason: String?
    public var date: Date?
    public var exportUntil: Date?
    public var retentionDays: Int?
    public var followersLost: Int?
    public var followingLost: Int?
    public var reference: String?

    public init() {}
}

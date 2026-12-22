import Foundation

/// What a notification tells of. A type this version does not know reads as a new notification.
public enum NotificationKind: String, Sendable, CaseIterable {
    case follow
    case followRequest = "follow_request"
    case followAccepted = "follow_accepted"
    case mention
    case boost
    case favourite
    case reaction
    case quote
    case pollClosed = "poll_closed"
    case moderationNotice = "moderation_notice"
    case reportResolved = "report_resolved"
    case adminReport = "admin_report"
    case adminSignUp = "admin_sign_up"
    case relationshipsSevered = "relationships_severed"
    case appealDecided = "appeal_decided"
    case adminAppeal = "admin_appeal"
    case adminWebhookDisabled = "admin_webhook_disabled"
    case adminHookFailing = "admin_hook_failing"
    case adminDomainListFailing = "admin_domain_list_failing"
    case adminCustomEmojiRequest = "admin_custom_emoji_request"
    case customEmojiRequestDecided = "custom_emoji_request_decided"
    case supporterPaymentFailed = "supporter_payment_failed"
    case supporterSubscriptionEnded = "supporter_subscription_ended"
    case supporterPlanRetired = "supporter_plan_retired"
    case accountMoved = "account_moved"
    case adminAccountMoved = "admin_account_moved"
    case serviceClosure = "service_closure"
    case adminServiceClosureDue = "admin_service_closure_due"
    case supporterServiceClosure = "supporter_service_closure"
    case voiceRoomStarted = "voice_room_started"
    case voiceRoomInvited = "voice_room_invited"
    case adminErrorGroup = "admin_error_group"
    case status
    case announcement
    case adminHookAppeal = "admin_hook_appeal"
    case hookAppealDecided = "hook_appeal_decided"
    case autoDeleteLimit = "auto_delete_limit"
    case scheduledStatusFailed = "scheduled_status_failed"
    case eventInvited = "event_invited"
    case eventScheduleConfirmed = "event_schedule_confirmed"
    case eventChanged = "event_changed"
    case eventCanceled = "event_canceled"
    case eventReminder = "event_reminder"
    case eventStarted = "event_started"
    case eventRoomUnavailable = "event_room_unavailable"
    case eventBoardPosted = "event_board_posted"
    case replyRequest = "reply_request"
    case boostRequest = "boost_request"
    case quoteRequest = "quote_request"
    case interactionAccepted = "interaction_accepted"
    case interactionRejected = "interaction_rejected"
    case unknown

    public init(name: String) { self = Self(rawValue: name) ?? .unknown }
}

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
    public var type: NotificationKind { NotificationKind(name: kind) }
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
    public var announcementRead: Bool?
    public var announcement: [ContentBlock]?
    public var subject: String?
    public var reaction: PostReaction?
    /// What people wrote or named, shown as it is.
    public var reason: String?
    /// An identifier of the server that the app puts into words: a state, an outcome or a cause.
    public var state: String?
    public var date: Date?
    public var exportUntil: Date?
    public var retentionDays: Int?
    public var followersLost: Int?
    public var followingLost: Int?
    public var reference: String?

    public init() {}
}

// What an account keeps on its server beside its posts: its preferences, its notifications, its emoji and its
// supporter subscription. The screens format these values; no text for the reader is made here or in the API.
import Foundation

/// The settings a notification of the server opens directly.
public enum AccountSection: Hashable, Sendable {
    case emojiRequests, membership
}

// MARK: Preferences

/// The preferences of an account that this app edits.
public struct AccountPreferences: Hashable, Sendable {
    /// The language of the server's web pages, a BCP 47 tag, or nil when it follows the browser.
    public var locale: String?
    /// An IANA name, or nil when it follows the device.
    public var timeZone: String?
    public var visibility: PostVisibility
    /// The language of new posts, a BCP 47 tag; `und` for none.
    public var postLanguage: String
    /// The languages timelines show; none shows them all.
    public var timelineLanguages: [String]
    public var requiresMediaDescription: Bool
    public var autoInsert: Bool
    public var smallCards: Bool
    public var rules: [InteractionKind: PostRule]

    public init(
        locale: String? = nil, timeZone: String? = nil, visibility: PostVisibility = .public,
        postLanguage: String = "und", timelineLanguages: [String] = [], requiresMediaDescription: Bool = false,
        autoInsert: Bool = true, smallCards: Bool = false, rules: [InteractionKind: PostRule] = [:]
    ) {
        self.locale = locale
        self.timeZone = timeZone
        self.visibility = visibility
        self.postLanguage = postLanguage
        self.timelineLanguages = timelineLanguages
        self.requiresMediaDescription = requiresMediaDescription
        self.autoInsert = autoInsert
        self.smallCards = smallCards
        self.rules = rules
    }

    /// What the timelines of this app take from the preferences.
    public var display: DisplayOptions {
        DisplayOptions(
            language: locale, zone: timeZone, autoInsert: autoInsert, smallCards: smallCards,
            languages: timelineLanguages)
    }
}

/// What others may do with a post.
public enum InteractionKind: String, Hashable, CaseIterable, Sendable {
    case reply, announce, quote
}

/// One preference and its new value.
public enum PreferenceChange: Hashable, Sendable {
    case locale(String?)
    case timeZone(String?)
    case visibility(PostVisibility)
    case postLanguage(String)
    case timelineLanguages([String])
    case requiresMediaDescription(Bool)
    case autoInsert(Bool)
    case smallCards(Bool)
    case rule(InteractionKind, PostRule)
}

extension PostRule {
    /// This rule with others allowed at once. Asking for approval only makes sense for a wider audience.
    public func allowing(_ audience: Audience) -> PostRule {
        var rule = PostRule(automatic: audience, manual: manual)
        if let manual, !rule.wider.contains(manual) { rule.manual = nil }
        return rule
    }
}

public struct DisplayOptions: Equatable, Sendable, Codable {
    public var language: String?
    public var zone: String?
    public var autoInsert: Bool
    public var smallCards: Bool
    public var languages: [String]

    public init(
        language: String? = nil, zone: String? = nil, autoInsert: Bool = true,
        smallCards: Bool = false, languages: [String] = []
    ) {
        self.language = language
        self.zone = zone
        self.autoInsert = autoInsert
        self.smallCards = smallCards
        self.languages = languages
    }

    public func accepts(_ language: String?) -> Bool {
        guard let language, !language.isEmpty, language != "und", !languages.isEmpty else { return true }
        return languages.contains { $0.lowercased() == language.lowercased() }
    }
}

// MARK: Notifications

/// A kind of notification that is delivered or not as one.
public enum DeliveryKind: String, Hashable, CaseIterable, Sendable {
    case mention, follow, boost, favourite, reaction, quote, voice, event, status, moderation, supporter, announcement
    case followRequest = "follow_request"
    case followAccepted = "follow_accepted"
    case interactionRequest = "interaction_request"
    case pollClosed = "poll_closed"
    case accountMoved = "account_moved"
    case adminReport = "admin_report"
    case adminSignUp = "admin_sign_up"
    case adminAppeal = "admin_appeal"
    case adminWebhookDisabled = "admin_webhook_disabled"
    case adminHookFailing = "admin_hook_failing"
    case adminHookAppeal = "admin_hook_appeal"
    case adminDomainListFailing = "admin_domain_list_failing"
    case adminCustomEmojiRequest = "admin_custom_emoji_request"
    case adminAccountMoved = "admin_account_moved"
    case adminServiceClosureDue = "admin_service_closure_due"
    case adminErrorGroup = "admin_error_group"
    case serviceClosure = "service_closure"
    case autoDeleteLimit = "auto_delete_limit"
    case scheduledStatusFailed = "scheduled_status_failed"

    public enum Topic: Hashable, CaseIterable, Sendable {
        case posts, people, events, server, administration
    }

    public var topic: Topic {
        switch self {
        case .mention, .boost, .favourite, .reaction, .quote, .interactionRequest, .pollClosed, .status,
            .scheduledStatusFailed:
            .posts
        case .follow, .followRequest, .followAccepted, .accountMoved: .people
        case .voice, .event: .events
        case .moderation, .serviceClosure, .supporter, .announcement, .autoDeleteLimit: .server
        case .adminReport, .adminSignUp, .adminAppeal, .adminWebhookDisabled, .adminHookFailing, .adminHookAppeal,
            .adminDomainListFailing, .adminCustomEmojiRequest, .adminAccountMoved, .adminServiceClosureDue,
            .adminErrorGroup:
            .administration
        }
    }
}

/// How one kind of notification reaches the account.
public struct NotificationDelivery: Hashable, Sendable, Identifiable {
    public enum Channel: Hashable, Sendable {
        case app, email
    }

    public struct Setting: Hashable, Sendable {
        public var enabled: Bool
        /// Whether the server decides it.
        public let fixed: Bool

        public init(enabled: Bool, fixed: Bool) {
            self.enabled = enabled
            self.fixed = fixed
        }
    }

    public let kind: DeliveryKind
    public let app: Setting
    /// Nil when this kind is never sent by email.
    public let email: Setting?
    public var id: DeliveryKind { kind }

    public init(kind: DeliveryKind, app: Setting, email: Setting?) {
        self.kind = kind
        self.app = app
        self.email = email
    }
}

/// Whose notifications are held back.
public enum NotificationSender: Hashable, CaseIterable, Sendable {
    case notFollowing, notFollower, newAccount, privateMention, limitedAccount
}

public enum NotificationAction: String, Hashable, CaseIterable, Sendable {
    case accept, filter, drop
}

// MARK: Profile and relationships

/// A badge of a role the account holds, which it may show on its profile.
public struct ProfileBadge: Hashable, Sendable, Identifiable {
    public let id: String
    public let label: String
    public var displayed: Bool

    public init(id: String, label: String, displayed: Bool) {
        self.id = id
        self.label = label
        self.displayed = displayed
    }
}

/// A server whose accounts, and those of its subdomains, the account does not see.
public struct MutedDomain: Hashable, Sendable, Identifiable {
    public let domain: String
    public let mutedAt: Date
    public var id: String { domain }

    public init(domain: String, mutedAt: Date) {
        self.domain = domain
        self.mutedAt = mutedAt
    }
}

/// Another account of the same person, which may move here.
public struct AccountAlias: Hashable, Sendable, Identifiable {
    public let uri: String
    /// `@` and its address, when the server knows it.
    public let handle: String?
    public var id: String { uri }

    public init(uri: String, handle: String?) {
        self.uri = uri
        self.handle = handle
    }
}

/// When the server deletes the account's posts by itself.
public struct RetentionPolicy: Hashable, Sendable {
    public enum Exception: Hashable, Sendable {
        case pinned, bookmarked, favourites, media, polls, articles
        case visibility(PostVisibility)
    }

    /// After how many days a post is deleted, or nil when none is.
    public let days: Int?
    public let keeps: [Exception]
    /// Posts with at least so many boosts or favourites stay; zero keeps none for it.
    public let keepsBoosts: Int
    public let keepsFavourites: Int
    /// The most days the server lets a post stay, and when that begins to hold.
    public let serverDays: Int?
    public let serverStart: Date?

    public init(
        days: Int?, keeps: [Exception], keepsBoosts: Int = 0, keepsFavourites: Int = 0, serverDays: Int? = nil,
        serverStart: Date? = nil
    ) {
        self.days = days
        self.keeps = keeps
        self.keepsBoosts = keepsBoosts
        self.keepsFavourites = keepsFavourites
        self.serverDays = serverDays
        self.serverStart = serverStart
    }
}

// MARK: Emoji

/// A custom emoji the account made.
public struct OwnEmoji: Hashable, Sendable, Identifiable {
    public let id: String
    public let shortcode: String
    public let image: URL?
    /// Whether the server shows it; one that is off stays text.
    public let enabled: Bool
    public var visibleInPicker: Bool
    public var category: String
    public var aliases: [String]

    public init(
        id: String, shortcode: String, image: URL?, enabled: Bool, visibleInPicker: Bool, category: String,
        aliases: [String]
    ) {
        self.id = id
        self.shortcode = shortcode
        self.image = image
        self.enabled = enabled
        self.visibleInPicker = visibleInPicker
        self.category = category
        self.aliases = aliases
    }
}

public enum OwnEmojiChange: Hashable, Sendable {
    case visibleInPicker(Bool)
    case names(category: String, aliases: [String])
}

/// How many emoji the account asked for this month.
public struct EmojiQuota: Hashable, Sendable {
    public let used: Int
    public let pending: Int
    /// Nil when there is no limit.
    public let limit: Int?
    public let resetsAt: Date
    public var allowsRequest: Bool { limit.map { used < $0 } ?? true }

    public init(used: Int, pending: Int, limit: Int?, resetsAt: Date) {
        self.used = used
        self.pending = pending
        self.limit = limit
        self.resetsAt = resetsAt
    }
}

/// A new emoji, or a new image of one, that the administrators decide about.
public struct EmojiRequest: Hashable, Sendable, Identifiable {
    public enum State: String, Hashable, CaseIterable, Sendable {
        case pending, approved, rejected, withdrawn, lapsed
    }

    public let id: String
    public let shortcode: String
    public let image: URL?
    public let replacesImage: Bool
    public let state: State
    public let reason: String?
    public let createdAt: Date

    public init(
        id: String, shortcode: String, image: URL?, replacesImage: Bool, state: State, reason: String?,
        createdAt: Date
    ) {
        self.id = id
        self.shortcode = shortcode
        self.image = image
        self.replacesImage = replacesImage
        self.state = state
        self.reason = reason
        self.createdAt = createdAt
    }
}

public struct EmojiSubmission: Sendable {
    public let shortcode: String
    public let replacing: String?

    public init?(shortcode: String, replacing: String? = nil) {
        if replacing == nil, !Self.isShortcode(shortcode) { return nil }
        self.shortcode = shortcode
        self.replacing = replacing
    }

    /// Whether the server takes `text` as a shortcode or an alias.
    public static func isShortcode(_ text: String) -> Bool {
        (2...30).contains(text.count)
            && text.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_") }
    }
}

// MARK: Supporting the server

public struct Price: Hashable, Sendable {
    public let amount: Decimal
    /// An ISO 4217 code.
    public let currency: String

    public init(amount: Decimal, currency: String) {
        self.amount = amount
        self.currency = currency
    }
}

public enum BillingInterval: String, Hashable, CaseIterable, Sendable {
    case month, year
}

/// The supporter plan of the account, and how far it is paid.
public struct SupporterMembership: Hashable, Sendable {
    public enum State: String, Hashable, CaseIterable, Sendable {
        case pending, active, canceling, lapsed, expired, revoked, abandoned
        case pastDue = "past_due"
    }

    public enum EndReason: String, Hashable, CaseIterable, Sendable {
        case lapsed, reversed, staff, canceled
        case planRetired = "plan_retired"
        case accountSuspended = "account_suspended"
        case accountClosed = "account_closed"
    }

    public struct Change: Hashable, Sendable {
        public let planName: String
        public let price: Price
        public let interval: BillingInterval
        public let date: Date

        public init(planName: String, price: Price, interval: BillingInterval, date: Date) {
            self.planName = planName
            self.price = price
            self.interval = interval
            self.date = date
        }
    }

    public let planName: String
    public let state: State
    public let price: Price
    public let interval: BillingInterval
    public let startedAt: Date
    public let periodEndsAt: Date?
    public let graceEndsAt: Date?
    public let endReason: EndReason?
    public let scheduledChange: Change?

    public init(
        planName: String, state: State, price: Price, interval: BillingInterval, startedAt: Date,
        periodEndsAt: Date? = nil, graceEndsAt: Date? = nil, endReason: EndReason? = nil,
        scheduledChange: Change? = nil
    ) {
        self.planName = planName
        self.state = state
        self.price = price
        self.interval = interval
        self.startedAt = startedAt
        self.periodEndsAt = periodEndsAt
        self.graceEndsAt = graceEndsAt
        self.endReason = endReason
        self.scheduledChange = scheduledChange
    }
}

public enum SupporterStatus: Hashable, Sendable {
    /// Why the account cannot take a plan.
    public enum Ineligibility: String, Hashable, CaseIterable, Sendable {
        case restricted
        case notLocal = "not_local"
        case emailUnverified = "email_unverified"
    }

    case member(SupporterMembership)
    case none(Ineligibility?)
}

/// What a server does to the accounts of another one.
public struct DomainRestriction: Hashable, Sendable, Identifiable {
    public enum Kind: String, Hashable, CaseIterable, Sendable {
        case limit, suspend
    }

    public let id: String
    public let domain: String
    public let kind: Kind
    public let comment: String?

    public init(id: String, domain: String, kind: Kind, comment: String?) {
        self.id = id
        self.domain = domain
        self.kind = kind
        self.comment = comment
    }
}

// MARK: The services

/// What a server says of itself to the reader it answers, with or without an account.
public protocol ServerInformationSource: Sendable {
    func serverProfile() async throws -> ServerProfile
    func domainRestrictions(cursor: String?) async throws -> ItemsPage<DomainRestriction>
    func supporters(cursor: String?) async throws -> ItemsPage<Account>
}

/// The settings of one account on its server. A write answers with what the server now holds.
public protocol AccountTools: ServerInformationSource {
    func preferences() async throws -> AccountPreferences
    func update(_ change: PreferenceChange) async throws -> AccountPreferences

    func notificationDelivery() async throws -> [NotificationDelivery]
    func deliver(_ kind: DeliveryKind, by channel: NotificationDelivery.Channel, enabled: Bool) async throws
        -> [NotificationDelivery]
    func notificationRules() async throws -> [NotificationSender: NotificationAction]
    func setRule(_ action: NotificationAction, for source: NotificationSender) async throws
        -> [NotificationSender: NotificationAction]

    func featuredTags() async throws -> [String]
    func setFeaturedTags(_ names: [String]) async throws -> [String]
    func badges() async throws -> [ProfileBadge]
    func setBadge(_ id: String, displayed: Bool) async throws -> ProfileBadge
    func isListedAsSupporter() async throws -> Bool
    func setListedAsSupporter(_ listed: Bool) async throws -> Bool

    func subscriptions(cursor: String?) async throws -> ItemsPage<Account>
    func unsubscribe(from account: String) async throws
    func mutedDomains(cursor: String?) async throws -> ItemsPage<MutedDomain>
    func muteDomain(_ domain: String) async throws -> MutedDomain
    func unmuteDomain(_ domain: String) async throws
    func aliases() async throws -> [AccountAlias]
    func retention() async throws -> RetentionPolicy

    func emojiDirectory() async throws -> [ComposerEmoji]
    /// The page of the account's emoji, and what the server says of its quota with every page.
    func ownEmojis(cursor: String?) async throws -> (quota: EmojiQuota, page: ItemsPage<OwnEmoji>)
    func updateEmoji(_ id: String, _ change: OwnEmojiChange) async throws -> OwnEmoji
    func deleteEmoji(_ id: String) async throws
    func emojiRequests(cursor: String?) async throws -> ItemsPage<EmojiRequest>
    func withdrawEmojiRequest(_ id: String) async throws -> EmojiRequest
    /// The largest file in bytes that the server takes for an emoji; nil when it does not tell.
    func emojiImageLimit() async throws -> Int64?
    func submitEmoji(_ request: EmojiSubmission, data: Data, mime: String) async throws -> EmojiRequest

    func supporterStatus() async throws -> SupporterStatus
}

public protocol AccountToolAccess: Sendable {
    func tools(for account: SignedInAccount) -> (any AccountTools)?
}

/// What a server tells a reader without an account.
public protocol PublicServerAccess: Sendable {
    func information(of server: ReaderContext) -> any ServerInformationSource
}

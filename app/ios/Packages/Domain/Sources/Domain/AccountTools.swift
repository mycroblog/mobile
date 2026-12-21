import Foundation

public enum AccountSection: String, Hashable, CaseIterable, Sendable {
    case retention = "Automatic deletion"
    case publishing = "Publishing and timelines"
    case delivery = "Notification delivery"
    case requests = "Notification rules"
    case tags = "Featured hashtags"
    case badges = "Profile badges"
    case subscriptions = "Post subscriptions"
    case domains = "Muted domains"
    case aliases = "Account aliases"
    case sessions = "Browser sessions"
    case apps = "Authorized apps"
    case invites = "Invitation links"
    case emojis = "My emoji"
    case emojiRequests = "Emoji requests"
    case directory = "Emoji directory"
    case plans = "Supporter plans"
    case tips = "Tip amounts"
    case supporters = "Supporters"
    case membership = "My subscription"
    case listing = "Supporter visibility"
    case about = "About This Server"
    case finance = "Detailed server finances"
    case costs = "Server expenses"
    case income = "Server income"
    case rates = "Exchange rates"
    case restrictions = "Server domain restrictions"
}

public enum AccountButton: String, Hashable, CaseIterable, Sendable {
    case revoke = "Revoke access"
    case unmute = "Unmute"
    case remove = "Remove"
    case unsubscribe = "Stop notifications"
    case display = "Show"
    case hide = "Hide"
    case withdraw = "Withdraw request"
    case delete = "Delete emoji"
    case mute = "Mute domain"
    case alias = "Add alias"
    case create = "Create invitation"
    case requestEmoji = "Request Emoji"
    case replaceImage = "Request Image Change"
    case edit = "Edit"
    case enable = "Enable"
    case disable = "Disable"
    case choose = "Change"
}

public struct AccountItem: Hashable, Sendable {
    public let title: String
    public let detail: String
    public let target: String
    public let buttons: [AccountButton]
    public let choices: [String]

    public init(
        _ title: String, _ detail: String = "", _ target: String = "", _ buttons: [AccountButton] = [],
        choices: [String] = []
    ) {
        self.title = title
        self.detail = detail
        self.target = target
        self.buttons = buttons
        self.choices = choices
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

public struct AccountToolPage: Sendable {
    public let options: DisplayOptions?
    public let items: [AccountItem]
    public let cursor: String?

    public let about: ServerProfile?

    public init(
        _ items: [AccountItem], cursor: String? = nil, options: DisplayOptions? = nil, about: ServerProfile? = nil
    ) {
        self.about = about
        self.options = options
        self.items = items
        self.cursor = cursor
    }
}

public struct EmojiSubmission: Sendable {
    public let shortcode: String
    public let replacing: String?

    public init?(shortcode: String, replacing: String? = nil) {
        if replacing == nil {
            guard (2...30).contains(shortcode.count),
                shortcode.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_") })
            else { return nil }
        }
        self.shortcode = shortcode
        self.replacing = replacing
    }
}

public protocol AccountTools: Sendable {
    func submitEmoji(_ request: EmojiSubmission, data: Data, mime: String) async throws
    func page(_ section: AccountSection, cursor: String?) async throws -> AccountToolPage
    func apply(_ section: AccountSection, target: String, action: AccountButton, input: String) async throws
}

public protocol AccountToolAccess: Sendable {
    func tools(for account: SignedInAccount) -> (any AccountTools)?
}

/// Public supporter lists can be read without an account when the server allows it.
public protocol PublicSupporterAccess: Sendable {
    func supporters(_ section: AccountSection, in context: ReaderContext, cursor: String?) async throws
        -> AccountToolPage
}

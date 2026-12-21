public enum AccountSection: String, Hashable, CaseIterable, Sendable {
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

public struct AccountToolPage: Sendable {
    public let items: [AccountItem]
    public let cursor: String?

    public init(_ items: [AccountItem], cursor: String? = nil) {
        self.items = items
        self.cursor = cursor
    }
}

public protocol AccountTools: Sendable {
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

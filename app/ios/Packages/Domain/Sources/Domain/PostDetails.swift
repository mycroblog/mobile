import Foundation

public enum PostDetailRequest: Sendable {
    case history
    case translation(String)
    case reactions, quotes
}

public struct PostTranslation: Sendable, Hashable {
    /// The BCP 47 tags of the two languages.
    public let source: String
    public let target: String
    public let provider: String?

    public init(source: String, target: String, provider: String?) {
        self.source = source
        self.target = target
        self.provider = provider
    }

    /// Whether the server knows the language it translated from.
    public var knowsSource: Bool { LanguageNames.isKnown(source) }
}

public struct PostDetailEntry: Sendable {
    public let title: String
    public let body: String
    public let warning: String
    public let date: Date?
    /// Who reacted, with `reaction`.
    public var account: Account?
    public var reaction: PostReaction?
    /// A post that quotes this one, and whether its author let it.
    public var quote: TimelineItem?
    public var approved = false
    public var translation: PostTranslation?

    public init(title: String = "", body: String = "", warning: String = "", date: Date? = nil) {
        self.title = title
        self.body = body
        self.warning = warning
        self.date = date
    }
}

public struct PostDetailPage: Sendable {
    public let entries: [PostDetailEntry]
    public let nextCursor: String?

    public init(_ entries: [PostDetailEntry], nextCursor: String? = nil) {
        self.entries = entries
        self.nextCursor = nextCursor
    }
}

public protocol PostDetailService: Sendable {
    func details(_ id: String, request: PostDetailRequest, cursor: String?) async throws -> PostDetailPage
    func revokeQuote(_ id: String, quoteID: String) async throws
}

public struct PostRule: Hashable, Codable, Sendable {
    public enum Audience: String, CaseIterable, Codable, Sendable {
        case nobody, mentioned, followers, everyone
    }

    public var automatic: Audience
    public var manual: Audience?

    public init(automatic: Audience, manual: Audience? = nil) {
        self.automatic = automatic
        self.manual = manual
    }

    public var wider: [Audience] { Array(Audience.allCases.drop(while: { $0 != automatic }).dropFirst()) }
}

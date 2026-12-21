import Foundation

public enum PostDetailRequest: Sendable {
    case history
    case translation(String)
    case reactions, quotes
}

public struct PostDetailEntry: Sendable {
    public let title: String
    public let body: String
    public let warning: String
    public let date: Date?
    public let profileID: String?
    public let postID: String?
    public let approved: Bool
    public let reaction: PostReaction?

    public init(
        title: String = "", body: String = "", warning: String = "", date: Date? = nil, profileID: String? = nil,
        postID: String? = nil, approved: Bool = false, reaction: PostReaction? = nil
    ) {
        self.title = title
        self.body = body
        self.warning = warning
        self.date = date
        self.profileID = profileID
        self.postID = postID
        self.approved = approved
        self.reaction = reaction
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

import Foundation

public struct ModerationDecision: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let kind: String
    public let reason: String
    public let state: String
    public let issued: Date
    public let expires: Date?
    public let lifted: Date?
    public let posts: [String]
    public let appealable: Bool
    public let deadline: Date?
    public let appeal: AppealResult?

    public init(
        id: String, kind: String, reason: String, state: String, issued: Date, expires: Date?, lifted: Date?,
        posts: [String], appealable: Bool, deadline: Date?, appeal: AppealResult?
    ) {
        self.id = id
        self.kind = kind
        self.reason = reason
        self.state = state
        self.issued = issued
        self.expires = expires
        self.lifted = lifted
        self.posts = posts
        self.appealable = appealable
        self.deadline = deadline
        self.appeal = appeal
    }

    public func canAppeal(at date: Date = .now) -> Bool {
        appealable && appeal == nil && (deadline ?? .distantFuture) > date
    }
}

public struct AppealResult: Codable, Equatable, Sendable {
    public let state: String
    public let submitted: Date
    public let decided: Date?
    public let reason: String?
    public let text: String?

    public init(state: String, submitted: Date, decided: Date?, reason: String? = nil, text: String? = nil) {
        self.state = state
        self.submitted = submitted
        self.decided = decided
        self.reason = reason
        self.text = text
    }
}

public protocol ModerationService: Sendable {
    func moderation(cursor: String?) async throws -> ItemsPage<ModerationDecision>
    func appealAction(_ id: String, text: String, key: String) async throws -> ModerationDecision
    func hookAppeal(_ id: String) async throws -> AppealResult
    func appealRefusal(_ id: String, post: String, comment: String, key: String) async throws -> AppealResult
}

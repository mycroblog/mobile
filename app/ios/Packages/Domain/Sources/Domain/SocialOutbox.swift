import Foundation

public enum PendingSocialAction: Codable, Sendable, Equatable {
    case favourite(Post, enabled: Bool)
    case follow(String, enabled: Bool)

    public var target: String {
        switch self {
        case .favourite(let post, _): "post:" + post.id
        case .follow(let account, _): "account:" + account
        }
    }
}

public struct PendingSocialItem: Sendable, Equatable, Identifiable, Codable {
    public let id: UUID
    public let action: PendingSocialAction
    public let created: Date
    public var retryAt: Date
    public var failed: Bool
    public var reason: String?

    public init(action: PendingSocialAction, now: Date = .now) {
        id = UUID()
        self.action = action
        created = now
        retryAt = now
        failed = false
    }
}

public protocol SocialOutbox: Sendable {
    func enqueue(_ action: PendingSocialAction) async throws
    func observe() -> AsyncStream<[PendingSocialItem]>
    func retry(_ id: UUID) async throws
    func discard(_ id: UUID) async throws
}

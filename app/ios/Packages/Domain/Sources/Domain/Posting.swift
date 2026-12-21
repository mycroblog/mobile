import Foundation

public enum PostVisibility: String, Sendable, Hashable, Codable, CaseIterable {
    case `public`, local, unlisted, `private`, direct
}

/// An attachment copied into the account's durable storage. Its ID names the local copy, never a server upload.
public struct DraftMedia: Sendable, Hashable, Codable, Identifiable {
    public let id: String
    public let name: String
    public let mimeType: String
    public var description: String
    public var focus: AttachmentFocus?

    public init(id: String, name: String, mimeType: String, description: String = "") {
        self.id = id
        self.name = name
        self.mimeType = mimeType
        self.description = description
    }
}

/// What the composer saves on every change, independently of its scene (ADR-0008 §6).
public struct PostDraft: Sendable, Hashable, Codable, Identifiable {
    public let id: String
    public let replyTo: String?
    public var originalTarget: String?
    public var separateDraft: Bool?
    public var needsApproval: Bool?
    public var missingTarget: Bool?
    public var eventID: String?
    public var poll: DraftPollSettings?
    public var quoteID: String?
    public var quoteIsRemote: Bool?
    public var quoteVisibility: PostVisibility?
    public var article: ArticleDraft?
    public var editingArticleID: String?
    public var savedMedia: [SavedMedia]?
    public var serverID: String?
    public var serverETag: String?
    public var scheduledAt: Date?
    public var policyJSON: Data?
    public var delivery: DraftDelivery?
    public var replyVisibility: PostVisibility?
    public var isNewMessage: Bool { replyTo == nil && replyVisibility == .direct }
    public var text = ""
    public var spoilerText = ""
    public var language = ""
    public var sensitive = false
    public var visibility: PostVisibility = .public
    public var media: [DraftMedia] = []

    public init(id: String = UUID().uuidString, replyTo: String? = nil) {
        self.id = id
        self.replyTo = replyTo
    }
}

public struct QueuedPost: Sendable, Hashable, Identifiable {
    public var id: String { draft.id }
    public let draft: PostDraft
    public let isUnsent: Bool
    public let reason: String?
    public var editable = false

    public init(draft: PostDraft, isUnsent: Bool, reason: String? = nil) {
        self.draft = draft
        self.isUnsent = isUnsent
        self.reason = reason
    }
}

public protocol PostOutbox: Sendable {
    func draft(target: String, in context: ReaderContext) throws -> PostDraft?
    func draft(replyTo: String?, in context: ReaderContext) throws -> PostDraft?
    func save(_ draft: PostDraft, in context: ReaderContext) throws
    func send(_ draft: PostDraft, in context: ReaderContext) throws
    func uploadCover(_ media: DraftMedia, draftID: String, in context: ReaderContext) async throws -> String
    func recover(_ id: String, in context: ReaderContext) throws -> PostDraft
    func retry(_ id: String, in context: ReaderContext) throws
    func discard(_ id: String, in context: ReaderContext) throws
    func hasWork(in context: ReaderContext) throws -> Bool
    @concurrent func stage(_ url: URL, mimeType: String, in context: ReaderContext) async throws -> DraftMedia
    func observe(in context: ReaderContext) -> AsyncThrowingStream<[QueuedPost], any Error>
}

extension PostOutbox {
    public func draft(target: String, in context: ReaderContext) throws -> PostDraft? {
        try draft(replyTo: target.isEmpty ? nil : target, in: context)
    }
}

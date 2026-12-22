import Foundation

/// The body of an article is rendered by the server in the post content.
public struct PostArticle: Sendable, Hashable, Codable {
    public let title: String
    public let summary: String
    public init(title: String, summary: String) {
        self.title = title
        self.summary = summary
    }
}

public struct ArticleDraft: Sendable, Hashable, Codable {
    public var title: String
    public var summary: String
    public var tags: String
    public init(title: String = "", summary: String = "", tags: String = "") {
        self.title = title
        self.summary = summary
        self.tags = tags
    }

    public var isValid: Bool {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return (1...200).contains(name.unicodeScalars.count) && summary.unicodeScalars.count <= 500
            && hashtags.count <= 10 && hashtags.allSatisfy { $0.unicodeScalars.count <= 257 }
    }

    public var hashtags: [String] {
        tags.split(whereSeparator: { $0.isWhitespace || $0 == "," }).map(String.init)
    }
}

public struct ArticlePreview: Sendable {
    public let content: [ContentBlock]
    public let summary: String
    public let bytes: Int
    public let maxBytes: Int
    public let images: Int
    public let maxImages: Int

    public init(content: [ContentBlock], summary: String, bytes: Int, maxBytes: Int, images: Int, maxImages: Int) {
        self.content = content
        self.summary = summary
        self.bytes = bytes
        self.maxBytes = maxBytes
        self.images = images
        self.maxImages = maxImages
    }
}

public struct AttachmentFocus: Codable, Hashable, Sendable {
    public var x: Double = 0
    public var y: Double = 0
    public init() {}
}

public struct SavedMedia: Sendable, Hashable, Codable, Identifiable {
    public let id: String
    public var description: String
    public var focus: AttachmentFocus?
    public var fromPost: Bool?
    /// The preview image, when it is known without asking the server.
    public var preview: URL?

    public init(id: String, description: String) {
        self.id = id
        self.description = description
    }
}

public enum DraftDelivery: Sendable, Hashable, Codable {
    case save
    case schedule(Date)
    case publish
}

extension PostDraft {
    /// Unique among the account's editable documents; never send this local key to the server.
    public var storageTarget: String {
        if let originalTarget { return originalTarget }
        if separateDraft == true { return "separate:" + id }
        if let eventID { return "board:\(eventID.utf8.count):\(eventID):" + (replyTo ?? "") }
        if let serverID { return "saved:" + serverID }
        if let editingArticleID { return "article:" + editingArticleID }
        if let quoteID { return "quote:" + quoteID }
        return isNewMessage ? "new-message" : replyTo ?? ""
    }

    public var attachmentCount: Int { media.count + (savedMedia?.count ?? 0) }
    public var canBeArticle: Bool {
        eventID == nil && replyTo == nil && quoteID == nil && poll == nil && visibility != .direct
            && spoilerText.isEmpty && attachmentCount <= 1 && media.allSatisfy { $0.mimeType.hasPrefix("image/") }
    }
}

/// Why the server did not publish a scheduled post.
public enum ScheduleFailure: Sendable, Hashable {
    case restricted, replyUnavailable, quoteUnavailable, mediaUnavailable, invalid, rejected, unknown
}

public struct SavedDraft: Sendable, Identifiable {
    public let id: String
    public let draft: PostDraft
    public let updated: Date
    public let failure: ScheduleFailure?

    public init(id: String, draft: PostDraft, updated: Date, failure: ScheduleFailure?) {
        self.id = id
        self.draft = draft
        self.updated = updated
        self.failure = failure
    }
}

public struct DraftVersion: Sendable {
    public let id: String
    public let tag: String?
    public init(id: String, tag: String?) {
        self.id = id
        self.tag = tag
    }
}

public protocol ArticleSaving: Sendable {
    func saveDraftVersion(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> DraftVersion
}

public protocol ServerEmojiSource: Sendable {
    func composerEmojis() async throws -> [ComposerEmoji]
}

public protocol DraftService: ArticleSaving, ServerEmojiSource {
    func articleImage(_ file: URL, mime: String) async throws -> String
    /// The preview image of an uploaded attachment, or nil when it has none.
    func mediaPreview(_ id: String) async throws -> URL?
    func postingDefaults() async throws -> PostingDefaults
    func sharedDraft(_ link: SharedLink, as account: SignedInAccount, defaults: PostingDefaults) async throws
        -> PostDraft
    func drafts(scheduled: Bool?, cursor: String?) async throws -> ItemsPage<SavedDraft>
    func serverDraft(_ id: String) async throws -> SavedDraft
    func deleteDraft(_ id: String) async throws
    func unscheduleDraft(_ id: String) async throws
    func articleSource(_ post: Post) async throws -> PostDraft
    func preview(_ draft: PostDraft) async throws -> ArticlePreview
}

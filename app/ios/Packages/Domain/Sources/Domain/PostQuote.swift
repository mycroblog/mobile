import Foundation

/// A single nonrecursive preview. Missing and inaccessible sources never carry the author's identity.
public struct PostQuote: Sendable, Hashable, Codable {
    public private(set) var state: String
    public private(set) var postID: String?
    public private(set) var author: Account?
    public private(set) var content = [ContentBlock]()
    public private(set) var articleTitle: String?
    public private(set) var mediaCount = 0
    public private(set) var contentWarning: [ContentRun]?
    public private(set) var filterLabel: String?
    public private(set) var visibility: PostVisibility?
    public private(set) var isSensitive = false
    public var isAvailable: Bool { postID != nil && author != nil }
    public var requiresReveal: Bool {
        state == "muted_account" || state == "blocked_domain" || filterLabel != nil || contentWarning != nil
            || isSensitive
    }

    public init(state: String, source: TimelineItem? = nil) {
        self.state = state
        guard ["accepted", "legacy", "muted_account", "blocked_domain"].contains(state), let source,
            source.post.eventID == nil, source.post.visibility != .direct
        else { return }
        let post = source.post
        postID = post.id
        author = source.author
        content = Self.excerpt(post.content)
        articleTitle = post.article?.title
        mediaCount = post.media.count + post.omittedMediaCount
        contentWarning = post.contentWarning
        filterLabel = post.filterLabel
        visibility = post.visibility
        isSensitive = post.isSensitive
    }

    /// The same preview under another state that shows its source.
    public func inState(_ state: String) -> PostQuote {
        var quote = self
        quote.state = state
        return quote
    }

    private static func excerpt(_ blocks: [ContentBlock]) -> [ContentBlock] {
        var remaining = 360
        var result = [ContentBlock]()
        for block in blocks.prefix(3) {
            var runs = [ContentRun]()
            for var run in block.runs {
                guard remaining > 0 else { break }
                if let text = run.text {
                    let prefix = text.prefix(remaining)
                    run.content = .text(String(prefix) + (prefix.endIndex == text.endIndex ? "" : "…"))
                    remaining -= prefix.count
                } else {
                    remaining -= 1
                }
                runs.append(run)
            }
            if !runs.isEmpty { result.append(ContentBlock(kind: block.kind, runs: runs, level: block.level)) }
            if remaining == 0 { break }
        }
        return result
    }
}

import AppData
import Domain
import Foundation

/// A server's threads: each post it has replies to nothing and has the replies `threads[id]`, each replying to it. A
/// post it does not have answers 404, as my does for a post that is gone or not visible. It fails with the errors
/// queued in `failures`, one per request. While it is held, a request waits until `release()`, so that a test sees
/// what the screen shows before the network answers.
@MainActor final class StubPostSource: AppData.PostSource {
    var threads: [String: [String]]
    /// The posts before each post, oldest first.
    var ancestors: [String: [String]] = [:]
    private(set) var requests = 0
    private var failures: [TimelineLoadError]
    private var waiting: [CheckedContinuation<Void, Never>] = []
    var isHeld = false

    init(threads: [String: [String]] = [:], failures: [TimelineLoadError] = []) {
        self.threads = threads
        self.failures = failures
    }

    private func answer() async throws {
        requests += 1
        if isHeld {
            await withCheckedContinuation { waiting.append($0) }
        }
        if !failures.isEmpty { throw failures.removeFirst() }
    }

    @MainActor func post(id: String, in context: ReaderContext) async throws -> PostPage {
        try await answer()
        guard threads[id] != nil else { throw TimelineLoadError.notFound }
        return PostPage(posts: [Self.post(id)], accounts: [Self.author], entryIDs: [id], nextCursor: nil)
    }

    @MainActor func context(of id: String, in context: ReaderContext) async throws -> ThreadContext {
        try await answer()
        guard let replies = threads[id] else { throw TimelineLoadError.notFound }
        let before = ancestors[id] ?? []
        return ThreadContext(
            posts: before.map { Self.post($0) } + replies.map { Self.post($0, replyingTo: id) },
            accounts: [Self.author],
            ancestorIDs: before,
            descendantIDs: replies
        )
    }

    /// Lets the requests that wait go on.
    func release() {
        isHeld = false
        let continuations = waiting
        waiting = []
        for continuation in continuations { continuation.resume() }
    }

    static let author = StubTimelineSource.author

    /// A post whose content is its ID, replying to `parent`.
    static func post(_ id: String, replyingTo parent: String? = nil) -> Post {
        Post(
            id: id,
            accountID: author.id,
            inReplyToID: parent,
            createdAt: Date(timeIntervalSince1970: 1_800_000_000),
            content: [ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text(id))])]
        )
    }
}

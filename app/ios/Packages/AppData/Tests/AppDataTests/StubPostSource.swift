import AppData
import Domain
import Foundation

/// A server's posts and their threads: each post has the posts it replies to, oldest first, and its replies, in the
/// server's order. A post it does not have answers 404 to both requests, as my does for a post that is gone or not
/// visible. It fails with the errors queued by `fail(with:)`, one per request, and counts the requests.
final class StubPostSource: AppData.PostSource, @unchecked Sendable {
    private let lock = NSLock()
    private var posts: [String: Post] = [:]
    private var ancestors: [String: [String]] = [:]
    private var descendants: [String: [String]] = [:]
    private var queuedFailures: [(any Error)?] = []
    private var requests: [String] = []

    /// Makes `id` a post of the server that replies to `ancestors` and has the replies `descendants`, each one a post
    /// that replies to the one named in `replies` (`[reply: post it replies to]`), else to `id`.
    func setThread(
        of id: String,
        ancestors: [String] = [],
        descendants: [String] = [],
        replies: [String: String] = [:],
        counts: [String: PostCounts] = [:]
    ) {
        lock.withLock {
            posts[id] = Self.post(id, replyingTo: ancestors.last, counts: counts[id])
            for (index, ancestor) in ancestors.enumerated() {
                posts[ancestor] = Self.post(
                    ancestor,
                    replyingTo: index == 0 ? nil : ancestors[index - 1],
                    counts: counts[ancestor]
                )
            }
            for descendant in descendants {
                posts[descendant] = Self.post(
                    descendant,
                    replyingTo: replies[descendant] ?? id,
                    counts: counts[descendant]
                )
            }
            self.ancestors[id] = ancestors
            self.descendants[id] = descendants
        }
    }

    /// Makes the post `id` gone: it answers 404 from now on.
    func remove(_ id: String) {
        lock.withLock {
            posts[id] = nil
            ancestors[id] = nil
            descendants[id] = nil
        }
    }

    /// Makes the next requests fail with `errors` in turn, nil for one that answers.
    func fail(with errors: (any Error)?...) {
        lock.withLock { queuedFailures += errors }
    }

    /// The requests so far, as `post <id>` and `context <id>`.
    var asked: [String] {
        lock.withLock { requests }
    }

    private func answer(_ request: String) throws {
        let failure: (any Error)? = lock.withLock {
            requests.append(request)
            return queuedFailures.isEmpty ? nil : queuedFailures.removeFirst()
        }
        if let failure { throw failure }
    }

    func post(id: String, in context: ReaderContext) async throws -> PostPage {
        try answer("post \(id)")
        guard let post = lock.withLock({ posts[id] }) else { throw TimelineLoadError.notFound }
        return PostPage(posts: [post], accounts: [StubServer.author], entryIDs: [id], nextCursor: nil)
    }

    func context(of id: String, in context: ReaderContext) async throws -> ThreadContext {
        try answer("context \(id)")
        let found: ([Post], [String], [String])? = lock.withLock {
            guard posts[id] != nil else { return nil }
            let ancestorIDs = ancestors[id] ?? []
            let descendantIDs = descendants[id] ?? []
            return ((ancestorIDs + descendantIDs).compactMap { posts[$0] }, ancestorIDs, descendantIDs)
        }
        guard let (threadPosts, ancestorIDs, descendantIDs) = found else { throw TimelineLoadError.notFound }
        return ThreadContext(
            posts: threadPosts,
            accounts: [StubServer.author],
            ancestorIDs: ancestorIDs,
            descendantIDs: descendantIDs
        )
    }

    /// A post whose content is its ID, replying to `parent`.
    static func post(_ id: String, replyingTo parent: String?, counts: PostCounts? = nil) -> Post {
        Post(
            id: id,
            accountID: StubServer.author.id,
            inReplyToID: parent,
            createdAt: Date(timeIntervalSince1970: 1_800_000_000),
            content: [ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text(id))])],
            counts: counts ?? PostCounts(replies: 0, boosts: 0, favourites: 0)
        )
    }
}

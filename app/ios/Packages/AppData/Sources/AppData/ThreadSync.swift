// The sync of the thread around a post (#43): it reads the post and its context from the server and writes them to the
// store as the same records the timelines use (ADR-0008 §2).
import API
import Domain
import Foundation

/// Reads a post and the thread around it. The sync uses it; a test passes a stub.
public protocol PostSource: Sendable {
    /// The post `id` of `context`, with its boosted post when it is a boost.
    ///
    /// - Throws: A `TimelineLoadError` (`.notFound` when the post is gone or not visible), or `CancellationError`.
    func post(id: String, in context: ReaderContext) async throws -> PostPage

    /// The ancestors and descendants of the post `id` of `context`.
    ///
    /// - Throws: A `TimelineLoadError` (`.notFound` when the post is gone or not visible), or `CancellationError`.
    func context(of id: String, in context: ReaderContext) async throws -> ThreadContext
}

extension RemoteTimelineSource: PostSource {
    public func post(id: String, in context: ReaderContext) async throws -> PostPage {
        try await client(of: context).post(id: id)
    }

    public func context(of id: String, in context: ReaderContext) async throws -> ThreadContext {
        try await client(of: context).context(of: id)
    }
}

extension TimelineSync {
    /// Reads the post `postID` and the thread around it again, and writes them to the store; a remote thread may have
    /// grown since it was last read. When the server answers 404, the store records that the post is gone or not
    /// visible. Used when a thread is opened and when it is pulled to refresh.
    ///
    /// - Throws: A `TimelineLoadError` (`.notFound` after recording it), or `CancellationError`.
    @concurrent public func refreshThread(of postID: String, in context: ReaderContext) async throws {
        try await updates.run {
            try await self.store.journal.asking { try await self.readThread(of: postID, asked: $0, in: context) }
        }
    }

    /// Shows the reader's new reply `page` at once in every thread that has the post it replies to.
    @concurrent func addReply(_ page: PostPage, in context: ReaderContext) async throws {
        try await updates.write { [store] in try await store.addReply(page, in: context) }
    }

    private func readThread(of postID: String, asked: Int, in context: ReaderContext) async throws {
        guard let postSource else { throw TimelineLoadError.invalidAnswer }
        do {
            async let post = postSource.post(id: postID, in: context)
            async let thread = postSource.context(of: postID, in: context)
            let (page, around) = try await (post, thread)
            try await store.write(thread: around, post: page, of: postID, asked: asked, in: context)
        } catch TimelineLoadError.notFound {
            try await store.writeGone(postID, asked: asked, in: context)
            throw TimelineLoadError.notFound
        }
    }
}

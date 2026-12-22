import Domain
import Foundation
import Testing

@testable import AppData

/// A thread is read into the store as the same post records the timelines use (ADR-0008 §2): a post changed in the
/// thread shows changed in the timeline. Refreshing reads the thread again, since a remote one may grow; a post that is
/// gone or not visible (404) is recorded as gone; a launch keeps the `maxThreads` threads read last.
struct ThreadSyncTests {
    let server = StubServer(pageSize: 10)
    let posts = StubPostSource()
    let store: TimelineStore
    let sync: TimelineSync

    init() throws {
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: server, postSource: posts)
    }

    func thread(of id: String, in context: ReaderContext = .test) async throws -> ThreadSnapshot {
        try await store.thread(of: id, in: context)
    }

    /// The thread as `id role depth`.
    func shown(_ id: String, in context: ReaderContext = .test) async throws -> [String] {
        try await thread(of: id, in: context).items.map { "\($0.id) \($0.entry.role) \($0.entry.depth)" }
    }

    @Test func theLimitIsThatOfTheDesign() {
        #expect(TimelineStore.maxThreads == 50)
    }

    @Test func aRefreshStoresThePostItsAncestorsAndItsReplies() async throws {
        posts.setThread(of: "f", ancestors: ["a1", "a2"], descendants: ["d1", "d2", "d3"], replies: ["d2": "d1"])

        try await sync.refreshThread(of: "f", in: .test)

        let snapshot = try await thread(of: "f")
        #expect(snapshot.wasLoaded)
        #expect(!snapshot.isGone)
        #expect(
            try await shown("f") == [
                "a1 ancestor 0", "a2 ancestor 0", "f focus 0", "d1 descendant 1", "d2 descendant 2", "d3 descendant 1",
            ]
        )
        #expect(snapshot.items.map { $0.post.content.plainText } == ["a1", "a2", "f", "d1", "d2", "d3"])
        #expect(snapshot.items.allSatisfy { $0.author.handle == "@author" })
        #expect(Set(posts.asked) == ["post f", "context f"])
    }

    @Test func aThreadNeverReadIsNotLoaded() async throws {
        let snapshot = try await thread(of: "f")

        #expect(snapshot.items.isEmpty)
        #expect(!snapshot.wasLoaded)
        #expect(!snapshot.isGone)
    }

    /// A post read on a timeline shows at once as its own thread, before the thread is read.
    @Test func beforeTheFirstReadTheThreadIsThePostOfTheTimeline() async throws {
        server.set(["p3", "p2", "p1"])
        try await sync.refresh(.local, in: .test)

        let snapshot = try await thread(of: "p2")

        #expect(snapshot.items.map(\.id) == ["p2"])
        #expect(snapshot.items.first?.entry.role == .focus)
        #expect(!snapshot.wasLoaded)
    }

    /// One record per post (ADR-0008 §1): what the thread said of a post last is what its timeline shows.
    @Test func aPostChangedInTheThreadShowsChangedInTheTimeline() async throws {
        server.set(["p2", "p1"])
        server.setCounts(PostCounts(replies: 0, boosts: 0, favourites: 0), of: "p1")
        try await sync.refresh(.local, in: .test)
        posts.setThread(
            of: "p1",
            descendants: ["r1"],
            counts: ["p1": PostCounts(replies: 1, boosts: 2, favourites: 3)]
        )

        try await sync.refreshThread(of: "p1", in: .test)

        let timeline = try await store.snapshot(of: .local, in: .test)
        #expect(timeline.items.first { $0.id == "p1" }?.post.counts == PostCounts(replies: 1, boosts: 2, favourites: 3))
        #expect(try await thread(of: "p1").items.first { $0.id == "p1" }?.post.counts.replies == 1)
        #expect(
            try await store.entryIDs(of: .local, in: .test) == ["p2", "p1"],
            "the thread changed the timeline's list"
        )
    }

    /// And what the timeline said of a post last is what its thread shows.
    @Test func aPostChangedInTheTimelineShowsChangedInTheThread() async throws {
        posts.setThread(of: "f", descendants: ["p1"])
        try await sync.refreshThread(of: "f", in: .test)
        server.set(["p1"])
        server.setCounts(PostCounts(replies: 4, boosts: 5, favourites: 6), of: "p1")

        try await sync.refresh(.local, in: .test)

        let reply = try await thread(of: "f").items.first { $0.id == "p1" }
        #expect(reply?.post.counts == PostCounts(replies: 4, boosts: 5, favourites: 6))
    }

    @Test func aThreadThatGrewShowsItsNewRepliesOnTheNextRefresh() async throws {
        posts.setThread(of: "f", ancestors: ["a1"], descendants: ["d1"])
        try await sync.refreshThread(of: "f", in: .test)
        posts.setThread(of: "f", ancestors: ["a1"], descendants: ["d1", "d2", "d3"], replies: ["d3": "d2"])

        try await sync.refreshThread(of: "f", in: .test)

        #expect(
            try await shown("f") == [
                "a1 ancestor 0", "f focus 0", "d1 descendant 1", "d2 descendant 1", "d3 descendant 2",
            ]
        )
    }

    @Test func aReplyRemovedOnTheServerLeavesTheThreadOnTheNextRefresh() async throws {
        posts.setThread(of: "f", descendants: ["d1", "d2"])
        try await sync.refreshThread(of: "f", in: .test)
        posts.setThread(of: "f", descendants: ["d2"])

        try await sync.refreshThread(of: "f", in: .test)

        #expect(try await thread(of: "f").items.map(\.id) == ["f", "d2"])
    }

    /// The reader's reply shows at once in the thread it was written in, below the replies its parent already has.
    @Test func aDeliveredReplyEntersEveryThreadThatShowsItsParent() async throws {
        posts.setThread(of: "f", descendants: ["d1", "d2", "d3"], replies: ["d2": "d1"])
        posts.setThread(of: "d1", ancestors: ["f"], descendants: ["d2"])
        posts.setThread(of: "other", descendants: ["o1"])
        for id in ["f", "d1", "other"] { try await sync.refreshThread(of: id, in: .test) }

        func reply(_ id: String, to parent: String) -> PostPage {
            PostPage(
                posts: [StubPostSource.post(id, replyingTo: parent)], accounts: [StubServer.author], entryIDs: [id],
                nextCursor: nil)
        }
        try await sync.addReply(reply("mine", to: "d1"), in: .test)
        try await sync.addReply(reply("mine", to: "d1"), in: .test)
        try await sync.addReply(reply("last", to: "f"), in: .test)

        let whole = try await shown("f")
        #expect(
            whole == [
                "f focus 0", "d1 descendant 1", "d2 descendant 2", "mine descendant 2", "d3 descendant 1",
                "last descendant 1",
            ])
        #expect(try await shown("d1") == ["f ancestor 0", "d1 focus 0", "d2 descendant 1", "mine descendant 1"])
        #expect(try await shown("other") == ["other focus 0", "o1 descendant 1"])
    }

    @Test func aPostThatIsGoneIsRecordedAsGone() async throws {
        await #expect(throws: TimelineLoadError.notFound) { try await sync.refreshThread(of: "f", in: .test) }

        #expect(try await thread(of: "f").isGone)
    }

    @Test func aPostThatWentAwayAfterItWasReadIsRecordedAsGone() async throws {
        posts.setThread(of: "f", descendants: ["d1"])
        try await sync.refreshThread(of: "f", in: .test)
        posts.remove("f")

        await #expect(throws: TimelineLoadError.notFound) { try await sync.refreshThread(of: "f", in: .test) }

        #expect(try await thread(of: "f").isGone)
    }

    @Test(arguments: [TimelineLoadError.rateLimited(retryAfter: 30), .rateLimited(retryAfter: nil), .unreachable])
    func aFailedRefreshThrowsItsErrorAndKeepsTheThread(_ error: TimelineLoadError) async throws {
        posts.setThread(of: "f", ancestors: ["a1"], descendants: ["d1"])
        try await sync.refreshThread(of: "f", in: .test)
        let before = try await shown("f")
        posts.setThread(of: "f", ancestors: ["a1"], descendants: ["d1", "d2"])
        posts.fail(with: error, error)

        await #expect(throws: error) { try await sync.refreshThread(of: "f", in: .test) }

        let after = try await thread(of: "f")
        #expect(try await shown("f") == before)
        #expect(after.wasLoaded)
        #expect(!after.isGone)
    }

    @Test func eachServerHasItsOwnThreads() async throws {
        posts.setThread(of: "f", descendants: ["d1"])
        try await sync.refreshThread(of: "f", in: .test)

        let other = try await thread(of: "f", in: .other)

        #expect(other.items.isEmpty)
        #expect(!other.wasLoaded)
    }

    /// A launch keeps the 50 threads read last: the one read longest ago goes, even if it was stored first and read
    /// again.
    @Test func pruningKeepsTheThreadsReadLast() async throws {
        let threads = ids("t", TimelineStore.maxThreads + 2).reversed().map { $0 }
        for id in threads {
            posts.setThread(of: id, descendants: ["\(id)-reply"])
            try await sync.refreshThread(of: id, in: .test)
        }
        // The first thread is read again: the second is now the one read longest ago.
        try await sync.refreshThread(of: threads[0], in: .test)

        try await sync.prune()

        let kept = [threads[0]] + threads.dropFirst(3)
        for id in kept {
            let snapshot = try await thread(of: id)
            #expect(snapshot.wasLoaded, "the thread \(id), read among the last 50, was pruned")
            #expect(snapshot.items.map(\.id) == [id, "\(id)-reply"], "the thread \(id) lost its posts")
        }
        for id in threads[1...2] {
            let snapshot = try await thread(of: id)
            #expect(!snapshot.wasLoaded, "the thread \(id), read before the last 50, was kept")
            #expect(!snapshot.items.contains { $0.id == "\(id)-reply" }, "the posts of the pruned thread \(id) stayed")
        }
    }

    /// A post of a pruned thread that is on a timeline stays on the timeline.
    @Test func pruningAThreadKeepsItsPostsThatATimelineShows() async throws {
        server.set(["old-reply"])
        try await sync.refresh(.local, in: .test)
        posts.setThread(of: "old", descendants: ["old-reply"])
        try await sync.refreshThread(of: "old", in: .test)
        for id in ids("t", TimelineStore.maxThreads) {
            posts.setThread(of: id)
            try await sync.refreshThread(of: id, in: .test)
        }

        try await sync.prune()

        #expect(!(try await thread(of: "old")).wasLoaded)
        #expect(try await store.snapshot(of: .local, in: .test).items.map(\.id) == ["old-reply"])
    }

    @Test func anObserverSeesTheThreadLoad() async throws {
        posts.setThread(of: "f", descendants: ["d1"])
        var updates = store.observeThread(of: "f", in: .test).makeAsyncIterator()
        let first = try await updates.next()
        #expect(first?.wasLoaded == false)

        try await sync.refreshThread(of: "f", in: .test)

        var seen = first
        for _ in 0..<5 where seen?.items.map(\.id) != ["f", "d1"] {
            seen = try await updates.next()
        }
        #expect(seen?.items.map(\.id) == ["f", "d1"])
        #expect(seen?.wasLoaded == true)
    }
}

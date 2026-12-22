import API
import Domain
import Foundation
import Synchronization
import Testing

@testable import AppData

/// What one change costs the lists that read the store, and how long they may grow (#119).
struct StoreObservationTests {
    let context = ReaderContext(origin: URL(string: "https://my.example")!, accountID: "reader")
    let server = StubServer(pageSize: 20)
    let store: TimelineStore
    let sync: TimelineSync

    init() throws {
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: server)
    }

    private func edit(_ id: String, favourites: Int) -> TimelineEvent {
        let post = StubServer.post(id, counts: PostCounts(replies: 0, boosts: 0, favourites: favourites))
        return .edit(PostPage(posts: [post], accounts: [StubServer.author], entryIDs: [id], nextCursor: nil))
    }

    @Test func aChangedPostIsTheOnlyRecordDecodedAndTheOnlyRowThatDiffers() async throws {
        server.set(ids("p", 20), of: .home, in: context)
        try await sync.refresh(.home, in: context)
        let decoded = DecodedRecords()
        func read() async throws -> [TimelineItem] {
            try await store.writer.read { [context] db in
                try TimelineStore.snapshot(db, timeline: .home, context: context, reusing: decoded).items
            }
        }
        let before = try await read()
        #expect(decoded.decoded == 21, "twenty posts of one author")

        try await sync.apply(edit("p0007", favourites: 3), to: .home, in: context)
        let after = try await read()
        #expect(decoded.decoded == 22)
        #expect(zip(before, after).filter { $0 != $1 }.map(\.1.id) == ["p0007"])

        // What left the list is not kept, and is read again when it is back.
        try await store.deletePost("p0007", in: context)
        #expect(try await read().count == 19)
        try await sync.apply(edit("p0008", favourites: 1), to: .home, in: context)
        #expect(try await read() == store.snapshot(of: .home, in: context).items)
        #expect(decoded.decoded == 23)
    }

    @Test func aBurstPublishesItsLastStateWithoutEveryStep() async throws {
        server.set(ids("p", 20), of: .home, in: context)
        try await sync.refresh(.home, in: context)
        let published = Mutex<[Int]>([])
        let watching = Task { [store, context] in
            for try await snapshot in store.observe(.home, in: context) {
                let count = snapshot.items.first { $0.id == "p0001" }?.post.counts.favourites ?? 0
                published.withLock { $0.append(count) }
                if count == 50 { return }
            }
        }
        while published.withLock({ $0.isEmpty }) { await Task.yield() }
        let start = ContinuousClock.now
        for count in 1...50 { try await sync.apply(edit("p0001", favourites: count), to: .home, in: context) }
        let duration = ContinuousClock.now - start
        try await watching.value

        let values = published.withLock { $0 }
        #expect(values.last == 50)
        // The first change comes at once. After it there is one value for each rest, however slow the machine is.
        #expect(values.count <= 4 + Int(duration / TimelineStore.rest), "published \(values)")
        #expect(values.count < 50)
    }

    // MARK: Pruning during a session

    private func fill(_ timeline: PublicTimeline, _ count: Int, in context: ReaderContext) async throws {
        let page = PostPage(
            posts: ids("p", count).map { StubServer.post($0) }, accounts: [StubServer.author],
            entryIDs: ids("p", count),
            nextCursor: "more")
        try await store.write(
            pages: [page], entryIDs: page.entryIDs, paging: .init(olderCursor: "more", reachedEnd: false), of: timeline,
            in: context)
    }

    @Test func aListIsCutUnlessAReaderIsInThePartToCut() async throws {
        try await fill(.home, 30, in: context)
        try await fill(.local, 30, in: context)
        let posts = ids("p", 30)

        try await store.prune(maxEntries: 20, keeping: [posts[25]], in: context)
        #expect(try await store.entryIDs(of: .home, in: context) == posts)
        #expect(try await store.snapshot(of: .home, in: context).hasOlder)
        // Near the cut is too near: the list would end just below the reader.
        try await store.prune(maxEntries: 20, keeping: [posts[15]], in: context)
        #expect(try await store.entryIDs(of: .home, in: context) == posts)

        try await store.prune(maxEntries: 20, keeping: [posts[3]], in: context)
        let cut = try await store.snapshot(of: .home, in: context)
        #expect(cut.items.map(\.id) == Array(posts.prefix(20)))
        #expect(cut.isCutShort && !cut.hasOlder)
    }

    @Test func onlyTheContextAskedForIsCut() async throws {
        let other = ReaderContext(origin: context.origin, accountID: "other")
        try await fill(.home, 30, in: context)
        try await fill(.home, 30, in: other)
        try await store.prune(maxEntries: 20, in: context)
        #expect(try await store.entryIDs(of: .home, in: context).count == 20)
        #expect(try await store.snapshot(of: .home, in: other).items.count == 30)
    }

    @Test func aSocialListAndAnOpenThreadStayWhereAReaderIs() async throws {
        let posts = ids("s", 30)
        func page() -> SocialPage {
            SocialPage(
                entries: posts.map {
                    .post(TimelineItem(id: $0, post: StubServer.post($0), author: StubServer.author))
                }, nextCursor: "more")
        }
        for feed in [SocialFeed.bookmarks, .favourites] {
            try await store.writeSocial(page(), feed: feed, cursor: nil, in: context)
        }
        func count(_ feed: SocialFeed) async throws -> Int {
            try await store.writer.read { [context] db in
                try TimelineStore.socialPage(db, feed: feed, in: context).entries.count
            }
        }
        for id in ["t1", "t2"] {
            let post = PostPage(
                posts: [StubServer.post(id)], accounts: [StubServer.author], entryIDs: [id], nextCursor: nil)
            try await store.write(
                thread: ThreadContext(posts: [], accounts: [], ancestorIDs: [], descendantIDs: []), post: post, of: id,
                in: context)
        }
        try await store.prune(maxEntries: 20, maxThreads: 1, keeping: [posts[25], "t1"], in: context)
        #expect(try await count(.bookmarks) == 30)
        #expect(try await store.thread(of: "t1", in: context).items.count == 1)
        #expect(try await store.thread(of: "t2", in: context).items.count == 1)

        try await store.prune(maxEntries: 20, maxThreads: 1, in: context)
        #expect(try await count(.bookmarks) == 20)
        #expect(try await store.thread(of: "t1", in: context).items.isEmpty)
    }
}

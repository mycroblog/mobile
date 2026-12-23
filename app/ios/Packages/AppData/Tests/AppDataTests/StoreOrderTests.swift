import API
import Domain
import Foundation
import GRDB
import Testing

@testable import AppData

/// A server that answers each request at once, or when the test opens what it holds. An answer is made when it is
/// asked for, as that of a slow server is.
private actor HeldServer: TimelineStreamSource, NotificationSource, AppData.PostSource, FeedService {
    var home: [Post] = []
    var social = SocialPage(entries: [])
    var notices: [ServerNotification] = []
    var asked: [String] = []
    private var failures: [String: TimelineLoadError] = [:]
    private var held: [String: [CheckedContinuation<Void, Never>]] = [:]
    private var waiting: [String: [CheckedContinuation<Void, Never>]] = [:]
    private var events: AsyncStream<TimelineEvent>.Continuation?

    func set(home: [Post]) { self.home = home }
    func set(social: SocialPage) { self.social = social }
    func set(notices: [ServerNotification]) { self.notices = notices }
    func fail(_ request: String, with error: TimelineLoadError) { failures[request] = error }

    func hold(_ request: String) { held[request] = [] }

    func open(_ request: String) {
        let requests = held.removeValue(forKey: request) ?? []
        for request in requests { request.resume() }
    }

    /// Returns once `request` arrived and is held.
    func holds(_ request: String) async {
        if held[request]?.isEmpty == false { return }
        await withCheckedContinuation { waiting[request, default: []].append($0) }
    }

    func count(_ request: String) -> Int { asked.count { $0 == request } }

    func send(_ event: TimelineEvent) { events?.yield(event) }

    private func pass(_ request: String) async throws {
        asked.append(request)
        let failure = failures.removeValue(forKey: request)
        if held[request] != nil {
            await withCheckedContinuation { continuation in
                held[request]?.append(continuation)
                for test in waiting.removeValue(forKey: request) ?? [] { test.resume() }
            }
        }
        if let failure { throw failure }
    }

    func page(of timeline: PublicTimeline, in context: ReaderContext, cursor: String?) async throws -> PostPage {
        let start = cursor.flatMap(Int.init) ?? 0
        let posts = Array(home.dropFirst(start).prefix(3))
        let end = start + posts.count
        let answer = PostPage(
            posts: posts, accounts: [StubServer.author], entryIDs: posts.map(\.id),
            nextCursor: end < home.count ? String(end) : nil)
        try await pass(cursor == nil ? timeline.rawValue : "older")
        return answer
    }

    func stream(
        _ timeline: PublicTimeline, in context: ReaderContext,
        receive: @Sendable (TimelineEvent) async throws -> Void
    ) async throws {
        let (stream, events) = AsyncStream<TimelineEvent>.makeStream()
        self.events = events
        events.yield(.connected)
        for await event in stream { try await receive(event) }
    }

    func post(id: String, in context: ReaderContext) async throws -> PostPage {
        let answer = StoreOrderTests.page(home.filter { $0.id == id })
        try await pass("post")
        return answer
    }

    func context(of id: String, in context: ReaderContext) async throws -> ThreadContext {
        try await pass("thread")
        return ThreadContext(posts: [], accounts: [], ancestorIDs: [], descendantIDs: [])
    }

    func page(_ feed: SocialFeed, cursor: String?) async throws -> SocialPage {
        let answer = social
        try await pass("social")
        return answer
    }

    func conversation(_ id: String, markRead: Bool) async throws -> Conversation {
        try await pass("conversation")
        for case .conversation(let conversation) in social.entries where conversation.id == id { return conversation }
        throw TimelineLoadError.notFound
    }

    func hideConversation(_ id: String) async throws { try await pass("hide") }

    func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage {
        let answer = NotificationPage(items: notices, nextCursor: nil)
        try await pass("notifications")
        return answer
    }

    func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker {
        let answer = NotificationMarker(unreadCount: notices.count)
        try await pass("marker")
        return answer
    }

    func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification {
        throw TimelineLoadError.notFound
    }
    func updateNotificationMarker(through id: String, in context: ReaderContext) async throws -> NotificationMarker {
        .init(lastReadID: id, unreadCount: 0)
    }
    func dismissNotification(_ id: String, in context: ReaderContext) async throws {}
    func readNotification(_ id: String, in context: ReaderContext) async throws {}
    func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {}
    func readNotifications(_ ids: [String], in context: ReaderContext) async throws {}
}

/// No request holds back a write, and no late answer takes the place of one.
@Suite(.timeLimit(.minutes(1)))
struct StoreOrderTests {
    private let context = ReaderContext(origin: ReaderContext.test.origin, accountID: "me")
    private let server = HeldServer()
    private let store: TimelineStore
    private let sync: TimelineSync
    private let feeds: StoredSocialFeeds

    init() async throws {
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: server, postSource: server)
        feeds = StoredSocialFeeds(context: context, sync: sync, client: server)
        await server.set(home: ["b", "a"].map { StubServer.post($0) })
        try await sync.refresh(.home, in: context)
    }

    fileprivate static func page(_ posts: [Post]) -> PostPage {
        PostPage(posts: posts, accounts: [StubServer.author], entryIDs: posts.map(\.id), nextCursor: nil)
    }

    private func item(_ id: String) -> TimelineItem {
        TimelineItem(id: id, post: StubServer.post(id), author: StubServer.author)
    }

    private func notice(_ id: String) -> ServerNotification {
        ServerNotification(id: id, kind: "follow", createdAt: .now, isRead: false, account: StubServer.author)
    }

    private func liked(_ id: String) -> Post {
        StubServer.post(id, counts: PostCounts(replies: 0, boosts: 0, favourites: 1))
    }

    private func home() async throws -> [String] { try await store.entryIDs(of: .home, in: context) }

    private func arrives(_ id: String) async throws {
        try await sync.apply(.update(Self.page([StubServer.post(id)])), to: .home, in: context)
    }

    private func social(_ feed: SocialFeed) async throws -> SocialPage {
        try await store.writer.read { [context] in try TimelineStore.socialPage($0, feed: feed, in: context) }
    }

    /// Runs `body` while `load` waits for the server's answer to `request`, then lets that answer be written.
    private func during(
        _ request: String, _ load: @escaping @Sendable () async throws -> Void, body: () async throws -> Void
    ) async throws {
        await server.hold(request)
        let loading = Task { try await load() }
        await server.holds(request)
        do { try await body() } catch {
            await server.open(request)
            throw error
        }
        await server.open(request)
        try await loading.value
    }

    private func duringHomeRefresh(_ body: () async throws -> Void) async throws {
        try await during("home", { [sync, context] in try await sync.refresh(.home, in: context) }, body: body)
    }

    /// Waits until the store shows what `condition` asks for.
    private func eventually(_ condition: () async throws -> Bool) async throws {
        for _ in 0..<500 {
            if try await condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        Issue.record("The store never got there")
    }

    @Test func aProfileLoadsWhileHomeAndTheMarkerWait() async throws {
        await server.set(social: SocialPage(entries: [.post(item("p"))]))
        await server.hold("marker")
        try await duringHomeRefresh {
            try await sync.saveReadingPosition(ReadingPosition(anchorID: "a", offset: 0), of: .home, in: context)
            try await sync.apply(.notification(notice("n")), to: .home, in: context)
            _ = try await feeds.load(.accountPosts("author"), cursor: nil, pages: 1)
            #expect(try await social(.accountPosts("author")).entries.map(\.id) == ["p"])
            #expect(try await store.notifications(in: context).items.map(\.id) == ["n"])
        }
        await server.open("marker")
    }

    @Test func aSlowRefreshKeepsWhatWasDoneMeanwhile() async throws {
        await server.set(home: ["c", "b", "a"].map { StubServer.post($0) })
        try await duringHomeRefresh {
            try await sync.refreshThread(of: "b", in: context)
            #expect(try await store.thread(of: "b", in: context).items.map(\.id) == ["b"])
            try await sync.apply(.edit(Self.page([liked("b")])), to: .home, in: context)
            try await sync.apply(.delete("a"), to: .home, in: context)
            try await arrives("d")
            #expect(try await home() == ["d", "b"])
        }
        let shown = try await store.snapshot(of: .home, in: context).items
        #expect(shown.map(\.id) == ["d", "c", "b"])
        #expect(shown.last?.post.counts.favourites == 1)
    }

    @Test func aWriteThatBeganEndsWithoutWhoAskedForIt() async throws {
        let (began, start) = AsyncStream<Void>.makeStream()
        let released = DispatchSemaphore(value: 0)
        let screen = Task { [store] in
            try await store.transaction { db in
                try db.execute(sql: "CREATE TABLE half (id INTEGER)")
                start.finish()
                released.wait()
                try db.execute(sql: "INSERT INTO half VALUES (1)")
            }
        }
        for await _ in began {}
        screen.cancel()
        released.signal()
        _ = await screen.result
        #expect(try await store.writer.read { try Int.fetchOne($0, sql: "SELECT count(*) FROM half") } == 1)
    }

    @Test func aPostDeletedBeforeItsPageArrivesStaysDeleted() async throws {
        await server.set(home: ["c", "b", "a"].map { StubServer.post($0) })
        try await duringHomeRefresh { try await sync.apply(.delete("c"), to: .home, in: context) }
        #expect(try await home() == ["b", "a"])
        #expect(try await store.thread(of: "c", in: context) == .empty)
    }

    @Test func aThreadKeepsTheNewerPostAndTheReplyThatCame() async throws {
        try await sync.refreshThread(of: "b", in: context)
        let read: @Sendable () async throws -> Void = { [sync, context] in
            try await sync.refreshThread(of: "b", in: context)
        }
        try await during("thread", read) {
            try await sync.apply(.edit(Self.page([liked("b")])), to: .home, in: context)
            try await sync.addReply(Self.page([StubPostSource.post("r", replyingTo: "b")]), in: context)
        }
        let thread = try await store.thread(of: "b", in: context).items
        #expect(thread.map(\.id) == ["b", "r"])
        #expect(thread.first?.post.counts.favourites == 1)
        try await during("thread", read) {
            try await sync.apply(.delete("b"), to: .home, in: context)
        }
        #expect(try await store.thread(of: "b", in: context).isGone)
    }

    @Test func theLaterOfTwoRefreshesStays() async throws {
        try await duringHomeRefresh {
            await server.set(home: [liked("c"), StubServer.post("b")])
            let later = Task { [sync, context] in try await sync.refresh(.home, in: context) }
            try await eventually { await server.count("home") == 3 }
            await server.open("home")
            try await later.value
        }
        #expect(try await home() == ["c", "b"])
        #expect(try await store.snapshot(of: .home, in: context).items.first?.post.counts.favourites == 1)
    }

    @Test func anOlderPageDoesNotFollowAListThatWasReplaced() async throws {
        await server.set(home: ids("p", 20).map { StubServer.post($0) })
        try await sync.refresh(.home, in: context)
        let load: @Sendable () async throws -> Void = { [sync, context] in
            try await sync.loadOlder(.home, in: context)
        }
        try await during("older", load) {
            await server.set(home: [StubServer.post("new")])
            try await sync.refresh(.home, in: context)
        }
        #expect(try await home() == ["new"])
    }

    @Test func anOlderPageDoesNotFollowAListThatWasCut() async throws {
        await server.set(home: ids("p", 20).map { StubServer.post($0) })
        try await sync.refresh(.home, in: context)
        let before = try await home()
        let load: @Sendable () async throws -> Void = { [sync, context] in
            try await sync.loadOlder(.home, in: context)
        }
        try await during("older", load) { try await store.prune(maxEntries: 5, in: context) }
        #expect(try await home() == Array(before.prefix(5)))
    }

    @Test func notificationsKeepWhatCameWasReadAndWasDismissed() async throws {
        await server.set(notices: ["z", "y", "x"].map(notice))
        try await sync.refreshNotifications(in: context)
        let refresh: @Sendable () async throws -> Void = { [sync, context] in
            try await sync.refreshNotifications(in: context)
        }
        try await during("notifications", refresh) {
            try await sync.apply(.notification(notice("new")), to: .home, in: context)
            #expect(try await sync.readNotifications(["z"], in: context).isEmpty)
            try await sync.dismissNotifications(["y"], in: context)
        }
        let items = try await store.notifications(in: context).items
        #expect(items.map(\.id) == ["new", "z", "x"])
        #expect(items.map(\.isRead) == [false, true, false])
    }

    @Test func conversationsKeepWhatCameWasReadAndWasHidden() async throws {
        func chat(_ id: String, _ message: String, unread: Bool = true) -> SocialEntry {
            .conversation(Conversation(id: id, accounts: [], latest: item(message), unread: unread))
        }
        await server.set(social: SocialPage(entries: [chat("one", "1"), chat("two", "2"), chat("three", "3")]))
        let load: @Sendable () async throws -> Void = { [feeds] in
            _ = try await feeds.load(.conversations, cursor: nil, pages: 1)
        }
        try await load()
        try await during("social", load) {
            _ = try await feeds.markRead("one")
            try await feeds.hide("two")
            try await sync.apply(.social(.conversations, .init(entries: [chat("three", "4")])), to: .home, in: context)
        }
        #expect(
            try await social(.conversations).entries
                == [chat("three", "4"), chat("one", "1", unread: false)])
    }

    /// The answer says that the conversation is read, but not of the message that came since.
    @Test func aMessageThatComesDuringTheReadingIsUnread() async throws {
        func chat(_ message: String) -> SocialPage {
            SocialPage(
                entries: [.conversation(Conversation(id: "one", accounts: [], latest: item(message), unread: true))])
        }
        await server.set(social: chat("1"))
        _ = try await feeds.load(.conversations, cursor: nil, pages: 1)
        let read: @Sendable () async throws -> Void = { [feeds] in _ = try await feeds.markRead("one") }
        try await during("conversation", read) {
            try await sync.apply(.social(.conversations, chat("2")), to: .home, in: context)
        }
        #expect(try await social(.conversations) == chat("2"))
    }

    @Test func aBurstOfNotificationsReadsTheMarkerOnce() async throws {
        await server.set(notices: ["a", "b", "c"].map(notice))
        for id in ["a", "b", "c"] { try await sync.apply(.notification(notice(id)), to: .home, in: context) }
        #expect(await server.count("marker") == 0)
        try await eventually { try await store.notifications(in: context).unreadCount == 3 }
        #expect(await server.count("marker") == 1)
    }

    /// `y` was missed. Until the list is read again, a new post must not pass for the one after the newest known.
    @Test func eventsDoNotWaitForTheCatchUpNorHideWhatWasMissed() async throws {
        await server.set(home: ["z", "y", "x", "b", "a"].map { StubServer.post($0) })
        await server.hold("home")
        await server.hold("notifications")
        let following = Task { [sync, context] in try await sync.follow(.home, in: context) }
        await server.holds("home")
        await server.holds("notifications")
        await server.send(.update(Self.page([StubServer.post("later")])))
        await server.send(.notification(notice("n")))
        await server.send(.edit(Self.page([liked("a")])))
        try await eventually {
            try await store.thread(of: "a", in: context).items.first?.post.counts.favourites == 1
        }
        #expect(try await home() == ["b", "a"])
        try await sync.addOwn(Self.page([StubServer.post("own")]), in: context)
        #expect(try await home() == ["own", "b", "a"])
        await server.open("home")
        try await eventually { try await home() == ["later", "own", "z", "y", "x", "b", "a"] }
        await server.open("notifications")
        try await eventually { try await store.notifications(in: context).items.map(\.id) == ["n"] }
        try await arrives("last")
        #expect(try await home().first == "last")
        following.cancel()
        await sync.updates.stop()
    }

    @Test func aCatchUpThatFailedIsTriedAgain() async throws {
        await server.set(home: ["c", "b", "a"].map { StubServer.post($0) })
        await server.fail("home", with: .unreachable)
        await server.fail("notifications", with: .problem(title: "Forbidden", status: 403))
        let following = Task { [sync, context] in try await sync.follow(.home, in: context) }
        try await eventually { try await home() == ["c", "b", "a"] }
        following.cancel()
        await sync.updates.stop()
    }

    @Test func signingOutEndsWhatWaits() async throws {
        await server.hold("home")
        let refresh = Task { [sync, context] in try await sync.refresh(.home, in: context) }
        await server.holds("home")
        let leaving = Task { [sync] in await sync.updates.stop() }
        try await eventually { [sync] in
            do { try await sync.updates.write {} } catch { return true }
            return false
        }
        await server.open("home")
        await leaving.value
        await #expect(throws: (any Error).self) { try await refresh.value }
    }
}

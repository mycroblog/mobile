import API
import AppData
import Domain
import Foundation
import Testing

private actor NotificationServer: NotificationSource {
    var items = [ServerNotification]()
    var opened = [String]()
    var count = 0
    var refusesMarker = false
    var markers = 0
    var refused = Set<String>()
    var gone = Set<String>()
    /// Whether it changes several notifications in one request, as from 0.4.1 on.
    var together = true
    var requests = 0

    func change(together: Bool, gone: Set<String> = []) {
        self.together = together
        self.gone = gone
    }

    private func check(_ ids: [String]) throws {
        requests += 1
        if !together || !gone.isDisjoint(with: ids) { throw TimelineLoadError.notFound }
        if !refused.isDisjoint(with: ids) { throw TimelineLoadError.unreachable }
    }

    func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {
        try check(ids)
        items.removeAll { ids.contains($0.id) }
        count -= ids.count
    }

    func readNotifications(_ ids: [String], in context: ReaderContext) async throws {
        try check(ids)
        opened += ids
        count -= ids.count
    }

    func refuse(_ ids: Set<String>) { refused = ids }

    func refuseMarker() { refusesMarker = true }

    func offer(_ items: [ServerNotification], unread: Int) {
        self.items = items
        count = unread
    }

    func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage {
        let start = cursor.flatMap(Int.init) ?? 0
        let page = Array(items.dropFirst(start).prefix(3))
        let end = start + page.count
        return NotificationPage(items: page, nextCursor: end < items.count ? String(end) : nil)
    }

    func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification {
        guard let item = items.first(where: { $0.id == id }) else { throw TimelineLoadError.notFound }
        return item
    }

    func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker {
        if refusesMarker { throw TimelineLoadError.problem(title: "Forbidden", status: 403) }
        markers += 1
        return NotificationMarker(unreadCount: count)
    }

    func updateNotificationMarker(through id: String, in context: ReaderContext) async throws -> NotificationMarker {
        guard let index = items.firstIndex(where: { $0.id == id }) else { throw TimelineLoadError.notFound }
        count = index
        return NotificationMarker(lastReadID: id, unreadCount: count)
    }

    func dismissNotification(_ id: String, in context: ReaderContext) async throws {
        requests += 1
        if gone.contains(id) { throw TimelineLoadError.notFound }
        if refused.contains(id) { throw TimelineLoadError.unreachable }
        if let index = items.firstIndex(where: { $0.id == id }) {
            if index < count { count -= 1 }
            items.remove(at: index)
        }
    }

    func readNotification(_ id: String, in context: ReaderContext) async throws {
        if refused.contains(id) { throw TimelineLoadError.unreachable }
        opened.append(id)
        count -= 1
    }

    func page(of timeline: PublicTimeline, in context: ReaderContext, cursor: String?) async throws -> PostPage {
        PostPage(posts: [], accounts: [], entryIDs: [], nextCursor: nil)
    }
}

struct NotificationTests {
    private let server = NotificationServer()
    private let store: TimelineStore
    private let sync: TimelineSync
    private let context = ReaderContext(origin: ReaderContext.test.origin, accountID: "author")

    init() throws {
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: server)
    }

    private func item(_ id: String, kind: String = "follow", status: PostPage? = nil) -> ServerNotification {
        ServerNotification(
            id: id, kind: kind, createdAt: .now, isRead: false, account: StubServer.author, status: status)
    }

    @Test func notificationTargetsSurviveTheStoreAndPushResolution() async throws {
        var details = NotificationDetails()
        details.interactionID = "request"
        let approval = ServerNotification(
            id: "one", kind: "quote_request", createdAt: .now, isRead: false, details: details)
        await server.offer([approval], unread: 1)
        #expect(try await sync.resolveNotification("one", in: context)?.details == details)
        try await sync.refreshNotifications(in: context)
        #expect(try await store.notifications(in: context).items.first?.details == details)
    }

    @Test func markingThroughOneIDLeavesNewerNotificationsUnreadAndDismissRemovesOnlyOne() async throws {
        await server.offer([item("z"), item("a"), item("m")], unread: 3)
        try await sync.refreshNotifications(in: context)
        try await sync.markNotifications(through: "a", in: context)
        let first = try await store.notifications(in: context)
        #expect(first.items.map(\.isRead) == [false, true, true])
        #expect(first.unreadCount == 1)
        try await sync.dismissNotifications(["z"], in: context)
        let second = try await store.notifications(in: context)
        #expect(second.items.map(\.id) == ["a", "m"])
        #expect(second.unreadCount == 0)
        #expect(await server.opened.isEmpty)
    }

    @Test func anOlderAlertResolvesWithoutChangingTheListOrMarkingItRead() async throws {
        await server.offer([item("a"), item("b"), item("c"), item("d")], unread: 4)
        try await sync.refreshNotifications(in: context)
        let before = try await store.notifications(in: context)
        let target = try await sync.resolveNotification("d", in: context)
        #expect(target?.account == StubServer.author)
        #expect(target?.id == "d")
        #expect(await server.opened.isEmpty)
        #expect(try await store.notifications(in: context) == before)
        try await sync.loadOlderNotifications(in: context)
        #expect(try await store.notifications(in: context).items.last?.id == "d")
    }

    @Test func onlyTheOpenedItemIsMarkedAndTheBadgeComesFromTheServer() async throws {
        let items = [item("a"), item("b"), item("c"), item("d")]
        await server.offer(items, unread: 29)
        var changes = store.observeNotifications(in: context).makeAsyncIterator()
        #expect(try await changes.next() == .empty)
        try await sync.apply(.connected, to: .home, in: context)
        let first = try await changes.next()
        #expect(first?.items.map(\.id) == ["a", "b", "c"])
        #expect(first?.unreadCount == 29)
        #expect(first?.hasOlder == true)
        #expect(await server.opened.isEmpty)
        #expect(try await sync.readNotifications(["b"], in: context).isEmpty)
        #expect(await server.opened == ["b"])
        let read = try await store.notifications(in: context)
        #expect(read.items.map(\.isRead) == [false, true, false])
        #expect(read.unreadCount == 28)
        try await sync.apply(.notification(items[1]), to: .home, in: context)
        #expect(try await store.notifications(in: context) == read)
        try await sync.loadOlderNotifications(in: context)
        let marker = NotificationMarker(lastReadID: "c", unreadCount: 1)
        try await sync.apply(.notificationsRead(marker), to: .home, in: context)
        let updated = try await store.notifications(in: context)
        #expect(updated.items.map(\.isRead) == [false, true, true, true])
        #expect(updated.unreadCount == 1)
        #expect(!updated.hasOlder)
    }

    @Test func aGroupIsReadWithOneMarkerRequestAndKeepsEveryFailure() async throws {
        await server.offer([item("a"), item("b"), item("c")], unread: 3)
        try await sync.refreshNotifications(in: context)
        let before = await server.markers
        await server.change(together: false)
        await server.refuse(["a", "c"])
        #expect(try await sync.readNotifications(["a", "b", "c"], in: context) == ["a", "c"])
        #expect(await server.markers == before + 1)
        let after = try await store.notifications(in: context)
        #expect(after.items.map(\.isRead) == [false, true, false])
        #expect(after.unreadCount == 2)
        await #expect(throws: TimelineLoadError.self) {
            try await sync.dismissNotifications(["a", "b"], in: context)
        }
        #expect(try await store.notifications(in: context).items.map(\.id) == ["a", "c"])
    }

    @Test func severalAreChangedInOneRequest() async throws {
        await server.offer([item("a"), item("b"), item("c")], unread: 3)
        try await sync.refreshNotifications(in: context)
        #expect(try await sync.readNotifications(["a", "b"], in: context).isEmpty)
        #expect(await server.requests == 1)
        #expect(try await store.notifications(in: context).items.map(\.isRead) == [true, true, false])
        try await sync.dismissNotifications(["a", "b"], in: context)
        #expect(await server.requests == 2)
        #expect(try await store.notifications(in: context).items.map(\.id) == ["c"])
    }

    @Test func oneThatIsGoneDoesNotKeepTheOthersFromChanging() async throws {
        await server.offer([item("a"), item("b"), item("c")], unread: 3)
        try await sync.refreshNotifications(in: context)
        await server.change(together: true, gone: ["b"])
        try await sync.dismissNotifications(["a", "b"], in: context)
        #expect(await server.requests == 3)
        #expect(try await store.notifications(in: context).items.map(\.id) == ["c"])
    }

    @Test func severalReadOnAnotherDeviceShowAsRead() async throws {
        await server.offer([item("a"), item("b"), item("c")], unread: 9)
        try await sync.refreshNotifications(in: context)
        let json = #"{"unread_count":7,"ids":["a","c"]}"#
        let marker = try JSONDecoder().decode(NotificationMarker.self, from: Data(json.utf8))
        try await sync.apply(.notificationsRead(marker), to: .home, in: context)
        let read = try await store.notifications(in: context)
        #expect(read.items.map(\.isRead) == [true, false, true])
        #expect(read.unreadCount == 7)
    }

    @Test func anUnavailableMarkerDoesNotStopHomeOrLoseAnEvent() async throws {
        await server.refuseMarker()
        try await sync.apply(.connected, to: .home, in: context)
        try await sync.apply(.notification(item("follow")), to: .home, in: context)
        #expect(try await store.notifications(in: context).items.map(\.id) == ["follow"])
    }

    @Test func reconnectReplacesOverlappingPagesAndDropsOfflineDismissals() async throws {
        let items = [item("a"), item("b"), item("c"), item("d")]
        await server.offer(items, unread: 4)
        try await sync.refreshNotifications(in: context)
        try await sync.loadOlderNotifications(in: context)
        let current = [item("new"), items[0], items[2], items[3]]
        await server.offer(current, unread: 4)
        try await sync.apply(.connected, to: .home, in: context)
        #expect(try await store.notifications(in: context).items.map(\.id) == current.map(\.id))
        await server.offer([items[0]], unread: 1)
        try await sync.refreshNotifications(in: context)
        #expect(try await store.notifications(in: context).items.map(\.id) == ["a"])
    }

    @Test func livePostsShareCanonicalRecordsAndAreRemovedOnDeletionAndSignOut() async throws {
        var post = StubServer.post("post")
        func page(_ post: Post) -> PostPage {
            PostPage(posts: [post], accounts: [StubServer.author], entryIDs: [post.id], nextCursor: nil)
        }
        await server.offer([], unread: 6)
        try await sync.refreshNotifications(in: context)
        for kind in ["mention", "favourite", "boost"] {
            let notification = item(kind, kind: kind, status: page(post))
            try await sync.apply(.notification(notification), to: .home, in: context)
        }
        try await sync.apply(.notification(item("follow")), to: .home, in: context)
        try await sync.prune(maxEntries: 4)
        let items = try await store.notifications(in: context).items
        #expect(items.map(\.kind) == ["follow", "boost", "favourite", "mention"])
        #expect(items.first?.account == StubServer.author)
        #expect(items.last?.status?.post == post)
        #expect(try await store.thread(of: post.id, in: context).items.first?.post == post)
        post.counts.replies = 12
        try await sync.apply(.edit(page(post)), to: .local, in: context)
        let edits = try await store.notifications(in: context).items.compactMap { $0.status?.post }
        #expect(edits == [post, post, post])
        let other = ReaderContext(origin: context.origin, accountID: "other")
        #expect(try await store.notifications(in: other) == .empty)
        try await sync.apply(.delete(post.id), to: .home, in: context)
        let remaining = try await store.notifications(in: context)
        #expect(remaining.items.map(\.kind) == ["follow"])
        #expect(remaining.unreadCount == 3)
        try await sync.forget(context)
        #expect(try await store.notifications(in: context) == .empty)
    }
}

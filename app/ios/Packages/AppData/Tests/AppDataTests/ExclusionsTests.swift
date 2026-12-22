import API
import Domain
import Foundation
import Testing

@testable import AppData

/// A server that leaves out of its answers the entries and the notifications in `omitted`, as for a block or a mute.
private actor ExcludingServer: NotificationSource, ExclusionSource {
    let entries: [TimelineItem]
    var omitted = Set<String>()
    var known: [String: Relationship] = [:]
    var servers: [String] = []

    init(_ entries: [TimelineItem]) { self.entries = entries }

    func omit(_ ids: Set<String>) { omitted = ids }

    func answer(_ known: [String: Relationship], servers: [String]) {
        self.known = known
        self.servers = servers
    }

    func page(of timeline: PublicTimeline, in context: ReaderContext, cursor: String?) async throws -> PostPage {
        ExclusionsTests.page(entries.filter { !omitted.contains($0.id) })
    }

    func relationships(_ ids: [String], in context: ReaderContext) async throws -> [String: Relationship] {
        known.filter { ids.contains($0.key) }
    }

    func mutedServers(in context: ReaderContext) async throws -> [String] { servers }

    func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage {
        NotificationPage(
            items: entries.filter { !omitted.contains($0.id) }.map { ExclusionsTests.notification(from: $0) },
            nextCursor: nil)
    }

    func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker { .init(unreadCount: 0) }

    func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification {
        throw TimelineLoadError.notFound
    }
    func updateNotificationMarker(through id: String, in context: ReaderContext) async throws -> NotificationMarker {
        .init(unreadCount: 0)
    }
    func dismissNotification(_ id: String, in context: ReaderContext) async throws {}
    func readNotification(_ id: String, in context: ReaderContext) async throws {}
    func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {}
    func readNotifications(_ ids: [String], in context: ReaderContext) async throws {}
}

struct ExclusionsTests {
    private static let context = ReaderContext(origin: ReaderContext.test.origin, accountID: "me")
    private static let me = account("me", "@me")
    private static let bob = account("bob", "@bob@sub.remote.example")
    private static let carol = account("carol", "@carol")
    private static let notRemote = account("dave", "@dave@notremote.example")

    /// A post of bob, one of carol, carol's boost of bob, bob's boost of carol, carol's quote of bob, the reader's own
    /// boost of bob, a post of bob for a followed hashtag, and one of a server whose name only ends alike.
    private static let entries: [TimelineItem] = {
        var tagged = post("tagged", by: bob)
        tagged.followedTags = ["cats"]
        var quoting = post("quoting", by: carol)
        quoting.quote = PostQuote(
            state: "accepted", source: TimelineItem(id: "quoted", post: post("quoted", by: bob), author: bob))
        let bobs = post("bobs", by: bob)
        let carols = post("carols", by: carol)
        return [
            TimelineItem(id: "bobs", post: bobs, author: bob),
            TimelineItem(id: "carols", post: carols, author: carol),
            TimelineItem(id: "boost-of-bob", post: bobs, author: bob, boostedBy: carol),
            TimelineItem(id: "boost-by-bob", post: carols, author: carol, boostedBy: bob),
            TimelineItem(id: "quoting", post: quoting, author: carol),
            TimelineItem(id: "own-boost", post: bobs, author: bob, boostedBy: me),
            TimelineItem(id: "tagged", post: tagged, author: bob),
            TimelineItem(id: "alike", post: post("alike", by: notRemote), author: notRemote),
        ]
    }()
    private static let all = entries.map(\.id)

    private let server: ExcludingServer
    private let store: TimelineStore
    private let sync: TimelineSync
    private var context: ReaderContext { Self.context }

    init() async throws {
        server = ExcludingServer(Self.entries)
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: server)
        for timeline in [PublicTimeline.home, .federated] { try await sync.refresh(timeline, in: context) }
        try await sync.refreshNotifications(in: context)
        for feed in Self.feeds {
            try await store.writeSocial(
                SocialPage(entries: Self.entries.map(SocialEntry.post)), feed: feed, cursor: nil, asked: 0, in: context)
        }
    }

    private static let feeds: [SocialFeed] = [.list("friends"), .hashtag("cats"), .accountPosts("bob"), .bookmarks]

    private static func account(_ id: String, _ handle: String) -> Account {
        Account(id: id, displayName: [], handle: handle, avatar: nil)
    }

    private static func post(_ id: String, by author: Account) -> Post {
        Post(id: id, accountID: author.id, createdAt: Date(timeIntervalSince1970: 1_800_000_000), content: [])
    }

    static func page(_ items: [TimelineItem]) -> PostPage {
        let boosts = items.compactMap { item in
            item.boostedBy.map {
                Post(id: item.id, accountID: $0.id, boostOf: item.post.id, createdAt: item.post.createdAt, content: [])
            }
        }
        return PostPage(
            posts: items.map(\.post) + boosts,
            accounts: items.flatMap { [$0.author] + ($0.boostedBy.map { [$0] } ?? []) },
            entryIDs: items.map(\.id), nextCursor: nil)
    }

    /// A notification of whom `item` comes from.
    static func notification(from item: TimelineItem) -> ServerNotification {
        ServerNotification(
            id: item.id, kind: "mention", createdAt: item.post.createdAt, isRead: true,
            account: item.boostedBy ?? item.author)
    }

    private static func relationship(
        following: Bool = false, blocking: Bool = false, mute: MuteDetails? = nil, muting: Bool? = nil
    ) -> Relationship {
        var value = Relationship(
            following: following, requested: false, followsYou: false, muting: muting ?? (mute != nil),
            blocking: blocking)
        value.mute = mute
        return value
    }

    private func save(_ relationship: Relationship, of id: String = "bob") async throws {
        try await store.saveSocial(
            [SocialRecord(id: id, value: relationship)], as: .relationship, replacing: false, in: context)
    }

    private func muteServer(_ domain: String) async throws {
        try await store.saveSocial(
            [SocialRecord(id: domain, value: MutedDomain(domain: domain, mutedAt: .now))], as: .mutedServers,
            replacing: false, in: context)
    }

    private func home() async throws -> [String] { try await shown(.home).map(\.id) }

    private func shown(_ timeline: PublicTimeline) async throws -> [TimelineItem] {
        try await store.snapshot(of: timeline, in: context).items
    }

    private func shown(_ feed: SocialFeed) async throws -> [String] {
        try await store.writer.read { [context] in
            try TimelineStore.socialPage($0, feed: feed, in: context).entries.map(\.id)
        }
    }

    private func notified() async throws -> [String] {
        try await store.notifications(in: context).items.map(\.id)
    }

    private func quote() async throws -> PostQuote? {
        try await shown(.home).first { $0.id == "quoting" }?.post.quote
    }

    /// Everything is there as it was read.
    private func expectUntouched() async throws {
        #expect(try await shown(.home) == Self.entries)
        #expect(try await shown(.federated) == Self.entries)
        #expect(try await notified() == Self.all)
        for feed in Self.feeds { #expect(try await shown(feed) == Self.all) }
    }

    @Test func aFollowHidesAndChangesNothing() async throws {
        try await expectUntouched()
        try await save(Self.relationship(following: true))
        try await expectUntouched()
        try await save(Self.relationship())
        try await expectUntouched()
    }

    @Test(arguments: [true, false])
    func aBlockOrAMuteHidesWhomItNamesUntilItIsUndone(blocks: Bool) async throws {
        try await save(
            blocks
                ? Self.relationship(blocking: true)
                : Self.relationship(mute: .init(hideNotifications: true, expiresAt: nil)))
        let left = ["carols", "quoting", "alike"]
        #expect(try await home() == left)
        #expect(try await shown(.federated).map(\.id) == left)
        #expect(try await shown(.list("friends")) == left)
        #expect(try await shown(.hashtag("cats")) == left)
        // Bob made the post, the boost of Carol and the tagged post.
        #expect(try await notified() == ["carols", "boost-of-bob", "quoting", "own-boost", "alike"])
        #expect(try await quote()?.state == (blocks ? "blocked_account" : "muted_account"))
        #expect(try await quote()?.postID == (blocks ? nil : "quoted"))
        // What was opened on purpose follows the server.
        #expect(try await shown(.accountPosts("bob")) == Self.all)
        #expect(try await shown(.bookmarks) == Self.all)

        try await save(Self.relationship())
        try await expectUntouched()
    }

    @Test func aMuteThatKeepsTheNotificationsHidesNone() async throws {
        try await save(Self.relationship(mute: .init(hideNotifications: false, expiresAt: nil)))
        #expect(try await home() == ["carols", "quoting", "alike"])
        #expect(try await notified() == Self.all)
    }

    @Test func whatIsUnknownHidesNothing() async throws {
        try await save(Self.relationship(muting: true))
        try await expectUntouched()
        // The answer to another change tells no settings of a known mute, which stay.
        try await save(Self.relationship(mute: .init(hideNotifications: false, expiresAt: nil)))
        try await save(Self.relationship(following: true, muting: true))
        #expect(try await home() == ["carols", "quoting", "alike"])
        #expect(try await notified() == Self.all)
    }

    @Test func aMutedServerHidesWhatTheServerLeavesOut() async throws {
        try await muteServer("remote.example")
        // Home keeps the posts of whom the reader follows there, and what the reader boosted.
        #expect(try await home() == ["bobs", "carols", "boost-by-bob", "quoting", "own-boost", "alike"])
        #expect(
            try await shown(.list("friends")) == ["bobs", "carols", "boost-by-bob", "quoting", "own-boost", "alike"])
        let open = ["carols", "boost-by-bob", "quoting", "own-boost", "alike"]
        #expect(try await shown(.federated).map(\.id) == open)
        #expect(try await shown(.hashtag("cats")) == open)
        #expect(try await notified() == ["carols", "boost-of-bob", "quoting", "own-boost", "alike"])
        #expect(try await quote()?.state == "blocked_domain")

        try await store.forgetSocial(.mutedServers, id: "remote.example", in: context)
        try await expectUntouched()
    }

    @Test(.timeLimit(.minutes(1))) func aTimedMuteEndsByItself() async throws {
        try await save(
            Self.relationship(mute: .init(hideNotifications: true, expiresAt: .now.addingTimeInterval(1))))
        var seen: [Int] = []
        for try await snapshot in store.observe(.home, in: context) {
            seen.append(snapshot.items.count)
            if snapshot.items.count == Self.all.count { break }
        }
        #expect(seen == [3, Self.all.count])
        try await expectUntouched()
        let known = try await store.writer.read { [context] in
            try TimelineStore.socialRecords($0, .relationship, id: "bob", as: Relationship.self, in: context)
        }
        #expect(known.first?.value.muting == false)
    }

    @Test func aRefreshMeanwhileKeepsWhatIsHidden() async throws {
        try await save(Self.relationship(mute: .init(hideNotifications: true, expiresAt: nil)))
        await server.omit(["bobs", "boost-of-bob", "boost-by-bob", "own-boost", "tagged"])
        try await sync.refresh(.home, in: context)
        #expect(try await home() == ["carols", "quoting", "alike"])
        await server.omit(["bobs", "boost-by-bob", "tagged"])
        try await sync.refreshNotifications(in: context)
        #expect(try await notified() == ["carols", "boost-of-bob", "quoting", "own-boost", "alike"])
        let left = ["carols", "quoting", "alike"]
        for feed in Self.feeds.prefix(2) {
            try await store.writeSocial(
                SocialPage(entries: Self.entries.filter { left.contains($0.id) }.map(SocialEntry.post)),
                feed: feed, cursor: nil, asked: 0, in: context)
        }

        try await save(Self.relationship())
        try await expectUntouched()
    }

    @Test func aRefreshDropsWhatTheServerNoLongerHas() async throws {
        await server.omit(["bobs"])
        try await sync.refresh(.home, in: context)
        #expect(try await home() == Array(Self.all.dropFirst()))
    }

    @Test func whatEndedOnAnotherDeviceStopsHidingOnTheNextConnection() async throws {
        try await save(Self.relationship(blocking: true))
        try await muteServer("remote.example")
        await server.answer(["bob": Self.relationship(blocking: true)], servers: ["remote.example"])
        try await sync.apply(.connected, to: .home, in: context)
        #expect(try await home() == ["carols", "quoting", "alike"])
        await server.answer(["bob": Self.relationship()], servers: [])
        try await sync.apply(.connected, to: .home, in: context)
        try await expectUntouched()
    }

    @Test func anAnswerDoesNotOverwriteWhatWasSavedAfterItsQuestion() async throws {
        let asked = Date.now.addingTimeInterval(-10)
        try await save(Self.relationship(blocking: true))
        try await store.saveSocial(
            [SocialRecord(id: "bob", value: Self.relationship())], as: .relationship, replacing: false,
            unlessSavedSince: asked, in: context)
        #expect(try await home() == ["carols", "quoting", "alike"])
    }

    @Test func pruningKeepsWhatHides() async throws {
        try await save(Self.relationship(blocking: true))
        try await muteServer("remote.example")
        for id in ["x", "y", "z"] { try await save(Self.relationship(following: true), of: id) }
        try await store.prune(maxEntries: 1)
        let known = try await store.excluded(in: context)
        #expect(known.accounts == ["bob"])
        #expect(known.servers == ["remote.example"])
    }

    @Test func aNewFilterStillTakesTheQuotesAway() async throws {
        #expect(try await quote()?.postID == "quoted")
        try await store.expireQuotes(in: context)
        #expect(try await quote()?.postID == nil)
    }

    @Test func aQuoteTheServerHidForAMuteShowsAfterIt() async throws {
        var quoting = Self.post("quoting", by: Self.carol)
        quoting.quote = PostQuote(
            state: "muted_account",
            source: TimelineItem(id: "quoted", post: Self.post("quoted", by: Self.bob), author: Self.bob))
        try await store.receive(
            Self.page([TimelineItem(id: "quoting", post: quoting, author: Self.carol)]), addingTo: nil, in: context)
        #expect(try await quote()?.state == "muted_account")
        try await save(Self.relationship())
        #expect(try await quote()?.state == "accepted")
    }
}

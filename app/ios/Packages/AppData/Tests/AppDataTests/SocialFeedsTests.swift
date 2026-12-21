import Domain
import Foundation
import Testing

@testable import AppData

struct SocialFeedsTests {
    let context = ReaderContext(origin: URL(string: "https://one.example")!, accountID: "one")
    let actor = Account(id: "two", displayName: [], handle: "@bob", avatar: nil)

    @Test func refreshesAreScopedToTheAccountAndScreen() async throws {
        let sync = TimelineSync(store: try TimelineStore.inMemory(), source: StubServer(pageSize: 10))
        let other = ReaderContext(origin: context.origin, accountID: "other")
        let requests = await sync.updates.refreshes(for: .notificationRequests, in: context)
        let announcements = await sync.updates.refreshes(for: .announcements, in: context)
        let foreign = await sync.updates.refreshes(for: .notificationRequests, in: other)
        try await sync.apply(.refresh(.notificationRequests), to: .home, in: context)
        await sync.updates.stop()
        var received = 0
        for await _ in requests { received += 1 }
        for await _ in announcements { Issue.record("A request refreshed announcements") }
        for await _ in foreign { Issue.record("A request crossed accounts") }
        #expect(received == 1)
    }

    @Test func liveEventsPreserveOlderRowsAndReadReceiptsKeepTheirPosition() async throws {
        let store = try TimelineStore.inMemory()
        let sync = TimelineSync(store: store, source: StubServer(pageSize: 10))
        func item(_ id: String) -> TimelineItem {
            TimelineItem(id: id, post: Post(id: id, accountID: actor.id, createdAt: .now, content: []), author: actor)
        }
        func read(_ feed: SocialFeed) async throws -> SocialPage {
            try await store.writer.read { try TimelineStore.socialPage($0, feed: feed, in: context) }
        }
        let list = SocialFeed.list("friends")
        try await store.writeSocial(
            .init(entries: [.post(item("old"))], nextCursor: "more"), feed: list, cursor: nil, in: context)
        let update = SocialPage(entries: [.post(item("new"))])
        for _ in 0..<2 { try await sync.apply(.social(list, update), to: .home, in: context) }
        let posts = try await read(list)
        #expect(posts.entries.map(\.id) == ["new", "old"])
        #expect(posts.nextCursor == "more")

        let latest = Conversation(id: "one", accounts: [actor], latest: item("new"), unread: true)
        var previous = Conversation(id: "two", accounts: [actor], latest: item("old"), unread: true)
        let page = SocialPage(entries: [.conversation(latest), .conversation(previous)])
        try await store.writeSocial(page, feed: .conversations, cursor: nil, in: context)
        previous.unread = false
        let receipt = SocialPage(entries: [.conversation(previous)])
        try await sync.apply(.social(.conversations, receipt), to: .home, in: context)
        #expect(try await read(.conversations).entries == [.conversation(latest), .conversation(previous)])
    }

    @Test func relaunchAndPaginationResolveTheSamePostAsTheThread() async throws {
        let directory = URL.temporaryDirectory.appending(component: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appending(component: "reader.sqlite")
        var post = Post(id: "status", accountID: actor.id, createdAt: .now, content: [])
        let item = TimelineItem(id: post.id, post: post, author: actor)
        let conversation = Conversation(id: "chat", accounts: [actor], latest: item, unread: true)
        let initial = SocialPage(entries: [.post(item)], nextCursor: "more")
        var muted = SocialPage(entries: [.account(actor)])
        muted.mutes[actor.id] = MuteDetails(hideNotifications: true, expiresAt: Date(timeIntervalSince1970: 12345))
        do {
            let store = try TimelineStore.onDisk(at: file)
            try await store.writeSocial(initial, feed: .bookmarks, cursor: nil, in: context)
            var profile = initial
            profile.pinnedIDs = [post.id]
            try await store.writeSocial(profile, feed: .accountPosts(actor.id), cursor: nil, in: context)
            try await store.writeSocial(initial, feed: .accountPosts(actor.id), cursor: "more", in: context)
            try await store.writeSocial(
                .init(entries: [.conversation(conversation)]), feed: .conversations, cursor: nil, in: context)
            try await store.writeSocial(
                .init(entries: [.account(actor)]), feed: .following("one"), cursor: nil, in: context)
            try await store.writeSocial(muted, feed: .mutes, cursor: nil, in: context)
            try await store.prune(maxEntries: 100)
        }
        let store = try TimelineStore.onDisk(at: file)
        func read(_ feed: SocialFeed) async throws -> SocialPage {
            try await store.writer.read { try TimelineStore.socialPage($0, feed: feed, in: context) }
        }
        #expect(try await read(.conversations).entries == [.conversation(conversation)])
        try await store.updateConversation("chat", hidden: false, in: context)
        var readConversation = conversation
        readConversation.unread = false
        #expect(try await read(.conversations).entries == [.conversation(readConversation)])
        #expect(try await read(.following("one")).entries == [.account(actor)])
        #expect(try await read(.mutes) == muted)
        #expect(try await read(.following("one")).mutes.isEmpty)
        #expect(try await read(.bookmarks) == initial)
        let profile = try await read(.accountPosts(actor.id))
        #expect(profile.pinnedIDs == [post.id])
        #expect(profile.entries == [.post(item)])
        #expect(try await read(.accountPosts(actor.id, .media)).entries.isEmpty)
        try await store.writeSocial(initial, feed: .bookmarks, cursor: "more", in: context)
        #expect(try await read(.bookmarks).nextCursor == nil)
        post.counts.favourites += 1
        let changed = PostPage(posts: [post], accounts: [actor], entryIDs: [post.id], nextCursor: nil)
        try await store.receive(changed, addingTo: nil, in: context)
        #expect(try await read(.bookmarks).entries == [.post(TimelineItem(id: post.id, post: post, author: actor))])
        try await store.deletePost(post.id, in: context)
        #expect(try await read(.conversations).entries.isEmpty)
        #expect(try await read(.bookmarks).entries.isEmpty)
        try await store.forget(context)
        #expect(try await read(.following("one")).entries.isEmpty)
    }
}

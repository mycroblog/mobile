import Domain
import Foundation
import Testing

@testable import API
@testable import AppData

struct SocialFeedsTests {
    let context = ReaderContext(origin: URL(string: "https://one.example")!, accountID: "one")
    let actor = Account(id: "two", displayName: [], handle: "@bob", avatar: nil)

    @Test func theAuthorOfAStoredPostIsKnownBeforeTheirProfileIs() async throws {
        let store = try TimelineStore.inMemory()
        let post = Post(id: "post", accountID: actor.id, createdAt: .now, content: [])
        let page = SocialPage(entries: [.post(TimelineItem(id: post.id, post: post, author: actor))])
        try await store.writeSocial(page, feed: .bookmarks, cursor: nil, in: context)

        #expect(try await store.account(actor.id, in: context) == actor)
        #expect(try await store.account("nobody", in: context) == nil)
        let other = ReaderContext(origin: context.origin, accountID: "other")
        #expect(try await store.account(actor.id, in: other) == nil)
    }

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

    @Test func anArrivingMessageShowsInItsOpenConversation() async throws {
        let store = try TimelineStore.inMemory()
        let posts = StubPostSource()
        posts.setThread(of: "first", descendants: ["second"])
        posts.setThread(of: "other", descendants: [])
        let sync = TimelineSync(store: store, source: StubServer(pageSize: 10), postSource: posts)
        for id in ["first", "other"] { try await sync.refreshThread(of: id, in: context) }
        func shown(_ id: String) async throws -> [String] {
            for try await thread in store.observeThread(of: id, in: context) { return thread.items.map(\.id) }
            return []
        }
        func arrives(_ id: String, answering parent: String, unread: Bool = true) async throws {
            let message = StubPostSource.post(id, replyingTo: parent)
            let latest = TimelineItem(id: id, post: message, author: StubServer.author)
            let conversation = Conversation(id: "chat", accounts: [], latest: latest, unread: unread)
            try await sync.apply(
                .social(.conversations, SocialPage(entries: [.conversation(conversation)])), to: .home, in: context)
        }
        // The list of conversations was never read.
        try await arrives("third", answering: "second")
        #expect(try await shown("first") == ["first", "second", "third"])
        // The receipt for reading it brings the same message again.
        try await arrives("third", answering: "second", unread: false)
        try await arrives("fourth", answering: "third")
        #expect(try await shown("first") == ["first", "second", "third", "fourth"])
        #expect(try await shown("other") == ["other"])
    }

    @Test func anOpenPostAndWhatWasOpenedOfItAreFollowed() async throws {
        let store = try TimelineStore.inMemory()
        let sync = TimelineSync(store: store, source: StubServer(pageSize: 10))
        let feeds = StoredSocialFeeds(context: context, sync: sync, client: APIClient(origin: context.origin))
        let post = Post(id: "1", accountID: actor.id, createdAt: Date(timeIntervalSince1970: 0), content: [])
        let item = TimelineItem(id: "1", post: post, author: actor)
        try await store.writeSocial(.init(entries: [.post(item)]), feed: .bookmarks, cursor: nil, in: context)
        var seen = feeds.observe(post: "1").makeAsyncIterator()
        #expect(try await seen.next() == .some(item))
        try await store.deletePost("1", in: context)
        #expect(try await seen.next() == .some(nil))

        try await feeds.saveDisplayState(PostDisplayState(isContentOpen: true), of: "1")
        var states = feeds.observeDisplayStates().makeAsyncIterator()
        #expect(try await states.next()?["1"]?.isContentOpen == true)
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

    @Test func removingAnEntryKeepsTheOtherPagesAndTheCursor() async throws {
        let store = try TimelineStore.inMemory()
        let people = (1...4).map { Account(id: "\($0)", displayName: [], handle: nil, avatar: nil) }
        let first = SocialPage(entries: people[..<2].map { .account($0) }, nextCursor: "2")
        let second = SocialPage(entries: people[2...].map { .account($0) }, nextCursor: "4")
        try await store.writeSocial(first, feed: .blocks, cursor: nil, in: context)
        try await store.writeSocial(second, feed: .blocks, cursor: "2", in: context)
        try await store.removeSocial("3", from: .blocks, in: context)
        let page = try await store.writer.read { try TimelineStore.socialPage($0, feed: .blocks, in: context) }
        #expect(page.entries.map(\.id) == ["1", "2", "4"])
        #expect(page.nextCursor == "4")
    }

    @Test func recordsKeepTheOrderOfTheServerAndLeaveWithTheAccount() async throws {
        let store = try TimelineStore.inMemory()
        func names(in context: ReaderContext) async throws -> [String] {
            try await store.writer.read {
                try TimelineStore.socialRecords($0, .lists, id: nil, as: AccountList.self, in: context)
            }.map(\.value.name)
        }
        func save(_ names: [String]) async throws {
            let lists = names.map { SocialRecord(id: $0, value: AccountList(id: $0, name: $0, count: 0)) }
            try await store.saveSocial(lists, as: .lists, replacing: true, in: context)
        }
        try await save(["z", "a", "m"])
        #expect(try await names(in: context) == ["z", "a", "m"])
        try await save(["m", "z"])
        #expect(try await names(in: context) == ["m", "z"])
        let other = ReaderContext(origin: context.origin, accountID: "other")
        #expect(try await names(in: other).isEmpty)
        try await store.prune(maxEntries: 100)
        #expect(try await names(in: context) == ["m", "z"])
        try await store.forget(context)
        #expect(try await names(in: context).isEmpty)
    }

    @Test func aStoredProfileComesBackWithoutItsEditableSource() async throws {
        let store = try TimelineStore.inMemory()
        var profile = AccountProfile(
            account: actor, bio: [], followers: 3, following: 0, locked: true, sourceName: "Bob", sourceBio: "Hi")
        profile.details.fields = [ProfileField(name: "Site", value: [])]
        profile.details.room = ProfileRoom(id: "room", name: "Chat", role: "host", participants: 2)
        profile.editor = ProfileDraft()
        let record = SocialRecord(id: actor.id, value: profile)
        try await store.saveSocial([record], as: .profile, replacing: false, in: context)
        let stored = try await store.writer.read {
            try TimelineStore.socialRecords($0, .profile, id: actor.id, as: AccountProfile.self, in: context)
        }
        profile.editor = nil
        #expect(stored.map(\.value) == [profile])
    }

    @Test func loadsOfDifferentLanesOverlapWhileAnUpdateWaitsForAll() async throws {
        let updates = TimelineUpdates()
        let (gate, open) = AsyncStream<Void>.makeStream()
        let (log, note) = AsyncStream<String>.makeStream()
        let slow = Task {
            try await updates.run(lane: "slow") {
                note.yield("slow began")
                for await _ in gate { break }
                note.yield("slow ended")
            }
        }
        var events = log.makeAsyncIterator()
        #expect(await events.next() == "slow began")
        // This returns although the other lane still waits.
        try await updates.run(lane: "fast") { note.yield("fast") }
        #expect(await events.next() == "fast")
        async let live: Void = updates.run { note.yield("live") }
        open.yield()
        #expect(await events.next() == "slow ended")
        #expect(await events.next() == "live")
        try await slow.value
        try await live
    }

    @Test func eventsAreStoredAndBoardPostsAreTheCanonicalRecords() async throws {
        let store = try TimelineStore.inMemory()
        let event = EventInfo(
            id: "event", settings: EventDraft(schedule: .unchanged), organizer: actor,
            dates: EventTime(start: Date(timeIntervalSince1970: 100_000)), state: .scheduled)
        try await store.saveSocial([SocialRecord(id: "event", value: event)], as: .event, replacing: false, in: context)
        func events() async throws -> [EventInfo] {
            try await store.writer.read {
                try TimelineStore.socialRecords($0, .event, id: "event", as: EventInfo.self, in: context)
            }.map(\.value)
        }
        #expect(try await events() == [event])
        try await store.forgetSocial(.event, id: "event", in: context)
        #expect(try await events().isEmpty)

        var post = Post(id: "note", accountID: actor.id, createdAt: .now, content: [])
        func page() -> SocialPage {
            SocialPage(entries: [.post(TimelineItem(id: post.id, post: post, author: actor))])
        }
        try await store.writeSocial(page(), feed: .eventBoard("event"), cursor: nil, in: context)
        post.eventID = "event"
        try await store.writeSocial(page(), feed: .bookmarks, cursor: nil, in: context)
        let board = try await store.writer.read {
            try TimelineStore.socialPage($0, feed: .eventBoard("event"), in: context)
        }
        #expect(board == page())
    }
}

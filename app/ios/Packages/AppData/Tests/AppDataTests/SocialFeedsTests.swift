import Domain
import Foundation
import Testing

@testable import AppData

struct SocialFeedsTests {
    let context = ReaderContext(origin: URL(string: "https://one.example")!, accountID: "one")
    let actor = Account(id: "two", displayName: [], handle: "@bob", avatar: nil)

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

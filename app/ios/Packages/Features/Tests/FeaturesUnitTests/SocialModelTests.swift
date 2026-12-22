import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct SocialModelTests {
    @Test func everyPostFeedUsesTheSameReaderWithoutChangingConversationRows() {
        let posts: [SocialFeed] = [
            .accountPosts("1"), .accountPosts("2", .media), .favourites, .bookmarks, .list("3"), .hashtag("tag"),
            .posts("term"),
        ]
        let others: [SocialFeed] = [.conversations, .following("1"), .mutes, .accounts("term"), .tags("term")]
        #expect(posts.allSatisfy { $0.displaysPosts })
        #expect(others.allSatisfy { !$0.displaysPosts })
    }

    @Test func reactionChipsSendTheServerNameOrRemoveOnlyMyReaction() throws {
        let unicode = PostReaction(name: "👍", count: 3)
        let image = try #require(URL(string: "https://example.org/cat.png"))
        let cat = CustomEmoji(shortcode: "cat", url: image, staticURL: image)
        let local = PostReaction(name: "cat", count: 2, shortcode: "cat", emoji: cat)
        for reaction in [unicode, local] {
            guard case .react(let name) = reaction.tapAction else {
                Issue.record("Tapping an available emoji should react")
                return
            }
            #expect(name == reaction.name)
        }
        let mine = PostReaction(name: "👍", count: 1, me: true)
        guard case .unreact = mine.tapAction else {
            Issue.record("Tapping my reaction should remove it")
            return
        }
        let remote = PostReaction(name: "cat@other.org", count: 2, shortcode: "cat", domain: "other.org", emoji: cat)
        #expect(remote.tapAction == nil)
    }

    @Test func routesOnlyStructuredServerLinks() {
        let url = "https://example.org/@alice"
        let mention = ContentLink(kind: .mention, href: url)
        #expect(mention.route(mentions: [url: "123"]) == .profile("123"))
        #expect(mention.route(mentions: [:]) == nil)
        #expect(
            ContentLink(kind: .hashtag, href: "https://example.org/tags/cats").route(mentions: nil) == .hashtag("cats"))
        #expect(ContentLink(kind: .url, href: url).route(mentions: [url: "123"]) == nil)
    }

    @Test func restoredNavigationIsScopedToAccountServerAndTab() throws {
        let first = ReaderContext(origin: URL(string: "https://one.example")!, accountID: "alice")
        let second = ReaderContext(origin: URL(string: "https://two.example")!, accountID: "alice")
        let guest = ReaderContext(origin: first.origin)
        var paths = SocialPaths()
        paths[first, .profile] = [.followers("alice"), .profile("bob"), .thread("post")]
        paths[first, .directMessages] = [.conversation("message")]
        paths[second, .profile] = [.following("alice")]
        paths[guest, .profile] = [.profile("bob")]
        var restored = try #require(SocialPaths(rawValue: paths.rawValue))
        #expect(restored[first, .directMessages] == [.conversation("message")])
        #expect(restored[first, .profile] == paths[first, .profile])
        #expect(restored[second, .profile] == [.following("alice")])
        #expect(restored[guest, .profile].isEmpty)
        restored.keep(only: [second])
        #expect(restored[first, .profile].isEmpty)
        #expect(restored[first, .directMessages].isEmpty)
        #expect(restored[second, .profile] == [.following("alice")])
    }

    @Test func pollEligibilityChecksTheWholeBallot() {
        let now = Date.now
        func poll(multiple: Bool, voted: Bool = false) -> PostPoll {
            PostPoll(
                id: "poll", options: [.init(title: "A", votes: nil), .init(title: "B", votes: 3)],
                multiple: multiple, voted: voted, ownVotes: [], expired: false, expiresAt: now.addingTimeInterval(60),
                votes: 3)
        }
        #expect(poll(multiple: false).accepts([0], now: now))
        #expect(!poll(multiple: false).accepts([0, 1], now: now))
        #expect(poll(multiple: true).accepts([0, 1], now: now))
        #expect(!poll(multiple: true).accepts([0, 2], now: now))
        #expect(!poll(multiple: true).accepts([], now: now))
        #expect(!poll(multiple: true, voted: true).accepts([1], now: now))
        #expect(!poll(multiple: true).accepts([1], now: now.addingTimeInterval(60)))
    }

    @Test func failedActionStopsOverridingServerState() {
        var follow = PendingSocialItem(action: .follow("account", enabled: true))
        #expect(follow.enabled == true)
        follow.failed = true
        #expect(follow.enabled == nil)
    }

    @Test func aPostActionLeavesEveryOpenListCurrent() async throws {
        let model = StubSocial().model
        let feeds: [SocialFeed] = [
            .accountPosts("a"), .hashtag("tag"), .list("list"), .bookmarks, .followers("a"), .blocks,
        ]
        let before = feeds.map(model.version(of:))
        let post = Post(id: "post", accountID: "a", createdAt: .now, content: [])
        for action in [PostAction.boost, .unboost, .favourite, .unreact] { try await model.apply(action, to: post) }
        #expect(feeds.map(model.version(of:)) == before)
        // A new bookmark concerns the bookmarks alone.
        try await model.apply(.bookmark, to: post)
        #expect(model.version(of: .bookmarks) == before[3] + 1)
        #expect(model.version(of: .accountPosts("a")) == before[0])
        // A block can change every list of posts, but no list of accounts except the blocks.
        await model.changed(.relationship)
        #expect(model.version(of: .hashtag("tag")) == before[1])
        await model.changed(.audience)
        #expect(model.version(of: .hashtag("tag")) == before[1] + 1)
        #expect(model.version(of: .followers("a")) == before[4])
    }

    @Test func aChangedRelationshipIsKeptAndToldByWhatItDoes() async throws {
        let told = Told()
        let model = SocialModel(
            account: StubSocial.account,
            session: SocialSession(service: StubSocial(), changed: { change in await told.add(change) }))
        try await model.change(.follow, of: "a")
        #expect(model.relationships["a"]?.following == true)
        #expect(await told.audiences == 0)
        try await model.change(.mute(seconds: 0, hideNotifications: true), of: "a")
        #expect(model.relationships["a"]?.following == false)
        #expect(await told.audiences == 1)
        try await model.change(.unmute, of: "a")
        #expect(await told.audiences == 2)
    }

    @Test func aRefreshReadsAsManyPagesAsTheReaderHadLoaded() async {
        let service = StubSocial()
        service.people = ["a", "b", "c", "d", "e", "f", "g"]
        let model = service.model
        let feed = SocialFeed.followers("me")
        let results = SocialResults()
        await results.follow(feed, using: model, restoring: nil)
        await results.load(feed, using: model, more: true)
        #expect(results.entries.map(\.id) == ["a", "b", "c", "d"])

        // Coming back to a current list reads nothing.
        service.requests = []
        await results.follow(feed, using: model, restoring: nil)
        #expect(service.requests.isEmpty)

        service.people.removeAll { $0 == "a" }
        model.touch(feed)
        await results.follow(feed, using: model, restoring: nil)
        #expect(service.requests == ["newest", "2"])
        #expect(results.entries.map(\.id) == ["b", "c", "d", "e"])
        #expect(results.cursor == "4")

        // Another feed starts empty, and its failure is its own.
        service.fails = true
        await results.follow(.followers("other"), using: model, restoring: nil)
        #expect(results.entries.isEmpty)
        #expect(results.error != nil)
    }

    @Test func aRetryOfAFormReusesItsKeyAndAnswersHideTheRequestAtOnce() async throws {
        let service = StubSocial()
        let model = service.model
        service.fails = true
        await #expect(throws: TimelineLoadError.self) {
            try await model.perform(.saveList(id: nil, name: "Friends"), key: "attempt")
        }
        let action = CommunityAction.request(.interaction(nil), "one", accept: true)
        await #expect(throws: TimelineLoadError.self) { try await model.perform(action) }
        #expect(model.answered.isEmpty)
        service.fails = false
        try await model.perform(.saveList(id: nil, name: "Friends"), key: "attempt")
        #expect(service.keys.first == "attempt")
        #expect(service.keys.last == "attempt")
        try await model.perform(action)
        #expect(model.answered == ["one"])
    }

    @Test func aPageOfAccountsAsksOnceForItsRelationships() async throws {
        let service = StubSocial()
        let model = service.model
        try await model.loadRelationships(["a", "me", "b"])
        #expect(service.relationshipRequests == [["a", "b"]])
        try await model.follow("a", enabled: true)
        #expect(model.relationships["a"]?.following == true)
        #expect(model.relationships["b"]?.following == false)
    }

    @Test func aSlowAnswerKeepsAFollowMadeMeanwhile() async throws {
        let service = StubSocial()
        let model = service.model
        service.duringRelationships = { try await model.change(.follow, of: "a") }
        try await model.loadRelationships(["a", "b"])
        #expect(model.relationships["a"]?.following == true)
        #expect(model.relationships["b"]?.following == false)
    }

    @Test func aSlowAnswerKeepsWhatTheStoreLearnedMeanwhile() async throws {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let model = service.model
        let watching = Task { await model.observe() }
        defer { watching.cancel() }
        service.duringRelationships = {
            // As the queue does when it sent a follow.
            let followed = SocialRecord(id: "a", value: StubSocial.relationship(following: true))
            try await feeds.save([followed], as: .relationship, replacing: false)
            #expect(await eventually { model.relationships["a"] != nil })
        }
        try await model.loadRelationships(["a"])
        #expect(model.relationships["a"]?.following == true)
        #expect(feeds.values(.relationship, as: Relationship.self).map(\.following) == [true])
    }
}

private actor Told {
    var audiences = 0

    func add(_ change: SocialChange) {
        if case .audience = change { audiences += 1 }
    }
}

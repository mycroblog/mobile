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
}

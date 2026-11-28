import API
import Domain
import Foundation
import Testing

/// A post, shared/fixtures/thread/status.json, and its `GET /api/v1/statuses/{id}/context`, thread/context.json, show
/// in the order and at the reply depths of thread/expected.json, as both apps must: the ancestors oldest first at depth
/// 0, the post at depth 0, then the descendants in the server's order, each one deeper by one than the post it replies
/// to, and at depth 1 when that one is not in the thread.
struct ThreadFixtureTests {
    struct Expected: Decodable {
        let items: [Item]
    }

    struct Item: Decodable, Hashable, CustomStringConvertible {
        let id: String
        let role: String
        let depth: Int

        init(id: String, role: String, depth: Int) {
            self.id = id
            self.role = role
            self.depth = depth
        }

        init(_ entry: ThreadEntry) {
            let role =
                switch entry.role {
                case .ancestor: "ancestor"
                case .focus: "focus"
                case .descendant: "descendant"
                }
            self.init(id: entry.id, role: role, depth: entry.depth)
        }

        var description: String { "\(id) \(role) \(depth)" }
    }

    static let focusID = "01890a5d-ac96-774b-bcce-b30209970003"

    static func status() throws -> PostPage {
        try PostPage(decodingStatusJSON: SharedFixture.data("thread/status.json"))
    }

    static func context() throws -> ThreadContext {
        try ThreadContext(decodingJSON: SharedFixture.data("thread/context.json"))
    }

    static func expected() throws -> [Item] {
        try SharedFixture.decode(Expected.self, from: "thread/expected.json").items
    }

    static func focus() throws -> Post {
        try #require(try status().posts.first { $0.id == focusID }, "status.json gave no post \(focusID)")
    }

    @Test func theStatusIsOneEntryOfThePostWithItsAuthorAndWhatItRepliesTo() throws {
        let page = try Self.status()

        #expect(page.entryIDs == [Self.focusID])
        let post = try Self.focus()
        #expect(post.inReplyToID == "01890a5d-ac96-774b-bcce-b30209970002")
        #expect(post.content.plainText == "the post")
        #expect(page.accounts.map(\.id).contains(post.accountID), "the author of the post is not in the page")
        let item = try #require(page.items.first)
        #expect(item.id == Self.focusID)
        #expect(item.author.handle == "@carol")
    }

    @Test func theContextHasTheAncestorsOldestFirstAndTheDescendantsInTheServersOrder() throws {
        let context = try Self.context()
        let expected = try Self.expected()

        #expect(context.ancestorIDs == expected.filter { $0.role == "ancestor" }.map(\.id))
        #expect(context.descendantIDs == expected.filter { $0.role == "descendant" }.map(\.id))
        let posts = Dictionary(uniqueKeysWithValues: context.posts.map { ($0.id, $0) })
        for id in context.ancestorIDs + context.descendantIDs {
            let post = try #require(posts[id], "the context has no post \(id)")
            #expect(
                context.accounts.contains { $0.id == post.accountID },
                "the author of \(id) is not in the context"
            )
        }
        #expect(posts["01890a5d-ac96-774b-bcce-b30209970001"]?.inReplyToID == nil)
        #expect(posts["01890a5d-ac96-774b-bcce-b30209970007"]?.inReplyToID == "01890a5d-ac96-774b-bcce-b30209970099")
    }

    @Test func theRuleGivesTheOrderRolesAndDepthsOfTheFixture() throws {
        let context = try Self.context()
        let posts = Dictionary(uniqueKeysWithValues: context.posts.map { ($0.id, $0) })
        let ancestors = try context.ancestorIDs.map { try #require(posts[$0]) }
        let descendants = try context.descendantIDs.map { try #require(posts[$0]) }

        let entries = ThreadEntry.entries(focus: try Self.focus(), ancestors: ancestors, descendants: descendants)

        #expect(entries.map(Item.init) == (try Self.expected()))
    }

    @Test func theContextGivesTheEntriesOfTheFixture() throws {
        let entries = try Self.context().entries(focus: try Self.focus())

        #expect(entries.map(Item.init) == (try Self.expected()))
    }
}

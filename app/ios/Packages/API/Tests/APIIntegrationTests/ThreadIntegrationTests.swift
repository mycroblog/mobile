import API
import Domain
import Foundation
import XCTest

/// A post and its thread from a local my without signing in. Its seed has a local post with replies, some of them
/// replies to a reply.
final class ThreadIntegrationTests: XCTestCase {
    /// The newest post of the local timeline that has replies.
    func postWithReplies(_ client: APIClient) async throws -> Post {
        let page = try await client.page(of: .local, limit: 40)
        return try XCTUnwrap(
            page.items.map(\.post).first { $0.counts.replies > 0 },
            "no post of the local timeline of the local my has replies"
        )
    }

    func testAPostIsReadByItsID() async throws {
        let client = try APIClient(origin: LocalMy.origin())
        let wanted = try await postWithReplies(client)

        let page = try await client.post(id: wanted.id)

        XCTAssertEqual(page.entryIDs, [wanted.id])
        let item = try XCTUnwrap(page.items.first)
        XCTAssertEqual(item.post.id, wanted.id)
        XCTAssertEqual(item.post.content, wanted.content)
        XCTAssertFalse(item.author.displayName.isEmpty, "the author of \(wanted.id) has no name")
    }

    func testTheContextOfAPostWithRepliesHasThemWithTheirAuthors() async throws {
        let client = try APIClient(origin: LocalMy.origin())
        let post = try await postWithReplies(client)

        let context = try await client.context(of: post.id)

        XCTAssertGreaterThanOrEqual(context.descendantIDs.count, post.counts.replies)
        let posts = Dictionary(uniqueKeysWithValues: context.posts.map { ($0.id, $0) })
        for id in context.ancestorIDs + context.descendantIDs {
            let reply = try XCTUnwrap(posts[id], "the context has no post \(id)")
            XCTAssertTrue(context.accounts.contains { $0.id == reply.accountID }, "the author of \(id) is missing")
        }
        let direct = context.descendantIDs.filter { posts[$0]?.inReplyToID == post.id }
        XCTAssertEqual(direct.count, post.counts.replies, "the replies to the post are not its replies count")

        let entries = context.entries(focus: post)
        XCTAssertEqual(entries.map(\.id), context.ancestorIDs + [post.id] + context.descendantIDs)
        XCTAssertEqual(entries.first { $0.id == post.id }?.role, .focus)
        for entry in entries where entry.role == .descendant {
            let parent = posts[entry.id]?.inReplyToID
            let parentDepth = parent == post.id ? 0 : entries.first { $0.id == parent }?.depth
            XCTAssertEqual(entry.depth, (parentDepth ?? 0) + 1, "the depth of \(entry.id) is not one below its parent")
        }
    }

    func testAPostThatDoesNotExistIsNotFound() async throws {
        let client = try APIClient(origin: LocalMy.origin())
        let missing = "01890a5d-ac96-774b-bcce-b30209979999"

        do {
            _ = try await client.post(id: missing)
            XCTFail("a post that does not exist was read")
        } catch let error as TimelineLoadError {
            XCTAssertEqual(error, .notFound)
        }
        do {
            _ = try await client.context(of: missing)
            XCTFail("the context of a post that does not exist was read")
        } catch let error as TimelineLoadError {
            XCTAssertEqual(error, .notFound)
        }
    }
}

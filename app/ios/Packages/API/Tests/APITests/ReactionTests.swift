import API
import Domain
import Foundation
import Testing

struct ReactionTests {
    private func sample() throws -> [String: Any] {
        let bytes = try SharedFixture.data("thread/status.json")
        return try #require(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
    }

    private var custom: [String: Any] {
        [
            "name": "wave", "shortcode": "wave",
            "emoji": [
                "shortcode": "wave", "url": "https://cdn.example/wave.gif",
                "static_url": "https://cdn.example/wave.png",
            ],
        ]
    }

    private func client(_ result: [String: Any]) throws -> APIClient {
        let bytes = try JSONSerialization.data(withJSONObject: result)
        return ThreadRequestTests.client(StubTransport(status: .ok, contentType: "application/json", body: bytes))
    }

    @Test func timelineAndEmbeddedBoostKeepCountsAndImagesEvenForVisitors() throws {
        var original = try sample()
        var remote = custom
        remote["domain"] = "remote.example"
        remote["name"] = "wave@remote.example"
        remote["count"] = 4
        original["reactions"] = [
            ["name": "🔥", "count": 9], remote,
            ["name": "gone", "shortcode": "gone", "count": 2],
        ]
        var boost = try sample()
        boost["id"] = "boost"
        boost["boost"] = original
        let data = try JSONSerialization.data(withJSONObject: ["items": [original, boost]])
        let items = try PostPage(decodingJSON: data).items
        #expect(items.count == 2)
        let post = try #require(items.first?.post)
        #expect(post.actions == nil)
        #expect(post.reactions.map(\.count) == [9, 4, 2])
        #expect(post.reactions.map(\.canReact) == [true, false, false])
        #expect(post.reactions.map(\.name) == ["🔥", "wave@remote.example", "gone"])
        #expect(post.reactions.compactMap(\.domain) == ["remote.example"])
        #expect(post.reactions.compactMap(\.emoji).first?.url.absoluteString == "https://cdn.example/wave.gif")
        #expect(post.reactions.compactMap(\.emoji).first?.staticURL.absoluteString == "https://cdn.example/wave.png")
        #expect(items.last?.post.reactions == post.reactions)
        #expect(try JSONDecoder().decode(Post.self, from: JSONEncoder().encode(post)) == post)
    }

    @Test func threadBoardAndSuccessfulChangesUseTheReturnedSummary() async throws {
        var status = try sample()
        var own = custom
        own["count"] = 3
        own["me"] = true
        status["reactions"] = [own]
        let expected = try PostPage(decodingStatusJSON: JSONSerialization.data(withJSONObject: status))
        let post = try #require(expected.items.first?.post)
        #expect(post.actions?.reaction == "wave")
        #expect(post.reactions.first?.me == true)
        #expect(post.reactions.first?.canReact == true)
        let context = try ThreadContext(
            decodingJSON: JSONSerialization.data(withJSONObject: ["ancestors": [status], "descendants": []]))
        #expect(context.posts.first?.reactions == post.reactions)
        let reacted = try await client(status).changePost(post, action: .react("wave"))
        #expect(reacted.items.first?.post == post)
        status["event_board"] = ["event_id": "event"]
        let board = try await client(["items": [status]]).board("event", cursor: nil)
        #expect(board.items.first?.post.reactions == post.reactions)
        status["reactions"] = [["name": "wave", "count": 2, "me": false]]
        let removed = try await client(status).changePost(post, action: .unreact)
        #expect(removed.items.first?.post.reactions.first?.count == 2)
        #expect(removed.items.first?.post.actions?.reaction == nil)
    }

    @Test func notificationAndReactorListKeepTheImageOutsideThePostSummary() async throws {
        let status = try sample()
        let account = try #require(status["account"])
        let date = "2026-11-28T03:00:00Z"
        let notification: [String: Any] = [
            "id": "id", "type": "reaction", "read": false, "created_at": date,
            "status": status, "reaction": custom, "account": account,
        ]
        let item = try ServerNotification(decodingJSON: JSONSerialization.data(withJSONObject: notification))
        #expect(item.details.reaction?.emoji?.shortcode == "wave")
        let reactor: [String: Any] = ["account": account, "created_at": date, "emoji": custom]
        let listing = try await client(["items": [reactor]]).details("post", request: .reactions, cursor: nil)
        #expect(listing.entries.first?.account?.handle == "@carol")
        #expect(listing.entries.first?.reaction == item.details.reaction)
    }
}

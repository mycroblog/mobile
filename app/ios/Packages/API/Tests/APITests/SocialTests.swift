import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct SocialTests {
    let origin = URL(string: "https://example.org")!

    @Test func relationshipUpdatesAreScopedToTheSelectedProfile() async throws {
        let body = Data(#"{"id":"friend","note":"At school","notify":true}"#.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let value = try await client.changeRelationship("friend", action: .setNote("At school"))
        #expect(value.note == "At school")
        #expect(value.subscribed)
        for action: RelationshipAction in [.deleteNote, .removeFollower, .subscribe, .unsubscribe] {
            _ = try await client.changeRelationship("friend", action: action)
        }
        #expect(transport.sent.allSatisfy { $0.request.path?.contains("/accounts/friend/") == true })
        #expect(
            transport.sent.map(\.operationID) == [
                "setAccountNote", "deleteAccountNote", "removeFollower", "subscribeAccount", "unsubscribeAccount",
            ])
    }

    @Test func savedPostsCarryTheReadersStateAndTheNextCursor() async throws {
        let json = String(decoding: try SharedFixture.data("thread/status.json"), as: UTF8.self)
        let status = json.replacingOccurrences(
            of: #""filtered": []"#,
            with: """
                "filtered": [], "favourited": true, "boosted": false, "bookmarked": true,
                "poll": {"id":"poll", "expired":false, "multiple":false, "votes_count":1,
                  "options":[{"title":"Tea"},{"title":"Coffee","votes_count":1}], "voted":true, "own_votes":[1]}
                """)
        let response = Data(#"{"items":[\#(status)],"next_cursor":"older"}"#.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: response)
        let client = APIClient(origin: origin, transport: transport)
        let page = try await client.page(.bookmarks, cursor: "previous")
        #expect(page.nextCursor == "older")
        guard case .post(let item) = page.entries.first else {
            Issue.record("No post")
            return
        }
        #expect(item.post.actions?.bookmarked == true)
        #expect(item.post.actions?.favourited == true)
        #expect(item.post.actions?.boosted == false)
        #expect(item.post.poll?.ownVotes == [1])
        #expect(item.post.poll?.options.first?.votes == nil)
        #expect(item.post.poll?.options.last?.votes == 1)
        #expect(transport.sent.first?.request.path?.contains("cursor=previous") == true)
    }

    @Test func offlineMutationsKeepTheReplayKeyAndSurfaceConnectivity() async throws {
        let transport = StubTransport(failingWith: URLError(.notConnectedToInternet))
        let client = APIClient(origin: origin, transport: transport)
        let post = Post(id: "post", accountID: "account", createdAt: .now, content: [])
        for _ in 0..<2 {
            await #expect(throws: TimelineLoadError.unreachable) {
                try await client.changePost(post, action: .favourite, key: "one")
            }
        }
        await #expect(throws: TimelineLoadError.unreachable) {
            try await client.changeRelationship("account", action: .unfollow, key: "two")
        }
        let header = try #require(HTTPField.Name("Idempotency-Key"))
        #expect(transport.sent.map { $0.request.headerFields[header] } == ["one", "one", "two"])
        #expect(transport.sent.map(\.operationID) == ["favouriteStatus", "favouriteStatus", "unfollowAccount"])
    }

    @Test func editingAPartialStatusNeverDropsItsAttachments() async {
        let transport = StubTransport(failingWith: URLError(.notConnectedToInternet))
        let client = APIClient(origin: origin, transport: transport)
        let post = Post(id: "post", accountID: "account", createdAt: .now, content: [], omittedMediaCount: 1)
        let source = PostSource(text: "Edited", warning: "", language: "")
        await #expect(throws: TimelineLoadError.invalidAnswer) {
            try await client.changePost(post, action: .edit(source))
        }
        #expect(transport.sent.isEmpty)
    }
}

import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

struct CommunityTests {
    let origin = URL(string: "https://example.org")!

    @Test func announcementArchiveIncludesEndedItems() async throws {
        let body = """
            {"items":[{"id":"a","title":"News","content":"<p>hello</p>","published_at":"2026-01-01T00:00:00Z",
            "revised_at":"2026-01-02T00:00:00Z","read":false,"ended":true}],"next_cursor":"older"}
            """
        let client = APIClient(
            origin: origin,
            transport: StubTransport(status: .ok, contentType: "application/json", body: Data(body.utf8)))
        let page = try await client.announcementHistory(cursor: "first")
        #expect(page.items.first?.ended == true)
        #expect(page.cursor == "older")
    }

    @Test func currentTagAndMemberships() async throws {
        let tag = #"{"name":"cats","url":"https://example.org/tags/cats","following":true}"#
        let client = APIClient(
            origin: origin, transport: StubTransport(status: .ok, contentType: "application/json", body: Data(tag.utf8))
        )
        let value = try await client.tagInfo("cats")
        #expect(value.following && value.url?.lastPathComponent == "cats")
        let lists = #"{"items":[{"id":"l","name":"News","members_count":2,"created_at":"2026-01-01T00:00:00Z"}]}"#
        let other = APIClient(
            origin: origin,
            transport: StubTransport(status: .ok, contentType: "application/json", body: Data(lists.utf8)))
        let result = try await other.memberships(account: "alice")
        #expect(result.first?.count == 2)
    }

    @Test func mutedAccountsKeepTheCursor() async throws {
        let body = try JSONSerialization.jsonObject(with: SharedFixture.data("thread/status.json"))
        let author = try #require((body as? [String: Any])?["account"])
        let page: [String: Any] = ["next_cursor": "older", "items": [["account": author, "hide_notifications": true]]]
        let transport = StubTransport(
            status: .ok, contentType: "application/json", body: try JSONSerialization.data(withJSONObject: page))
        let client = APIClient(origin: origin, transport: transport)
        let result = try await client.page(.mutes)
        #expect(result.nextCursor == "older")
        guard case .account(let account) = result.entries.first else {
            Issue.record("No muted account")
            return
        }
        #expect(account.handle == "@carol")
        #expect(result.mutes[account.id] == MuteDetails(hideNotifications: true, expiresAt: nil))
    }

    @Test func aMutedAccountIsReadWithTheSettingsOfItsMute() async throws {
        let body = try JSONSerialization.jsonObject(with: SharedFixture.data("thread/status.json"))
        let author = try #require((body as? [String: Any])?["account"] as? [String: Any])
        let id = try #require(author["id"] as? String)
        let muted = try JSONSerialization.data(withJSONObject: ["items": [["id": id, "muting": true]]])
        let mutes = try JSONSerialization.data(withJSONObject: [
            "items": [["account": author, "hide_notifications": false, "expires_at": "2030-01-01T00:00:00Z"]]
        ])
        let transport = RoutedTransport { $0 == "listMutes" ? mutes : muted }
        let result = try await APIClient(origin: origin, transport: transport).relationships([id])
        let end = try Date("2030-01-01T00:00:00Z", strategy: .iso8601)
        #expect(result[id]?.mute == MuteDetails(hideNotifications: false, expiresAt: end))
    }

    @Test func filterMatchesFoldAPostWithoutChangingItsContentWarning() throws {
        let status = String(decoding: try SharedFixture.data("thread/status.json"), as: UTF8.self)
        let match = #""filtered":[{"filter":{"id":"id","title":"Football"},"keyword_matches":["cup"]}]"#
        let json = Data(status.replacingOccurrences(of: #""filtered": []"#, with: match).utf8)
        let item = try #require(try PostPage(decodingStatusJSON: json).items.first)
        #expect(item.isContentHidden)
        #expect(item.isMediaHidden)
        #expect(item.post.displayedWarning?.first?.text == "Football")
        #expect(item.post.contentWarning == nil)
    }

    @Test func aListMemberUsesTheListAndAccountID() async throws {
        let transport = StubTransport(status: .noContent, contentType: nil, body: nil)
        let client = APIClient(origin: origin, transport: transport)
        try await client.updateCommunity(.member(list: "one", account: "two", add: true), key: "first")
        try await client.updateCommunity(.member(list: "one", account: "two", add: false), key: "second")
        #expect(transport.sent.map(\.operationID) == ["addListAccount", "removeListAccount"])
        #expect(transport.sent.allSatisfy { $0.request.path?.hasSuffix("/lists/one/accounts/two") == true })
    }

    @Test func duplicateKeywordsAndAnEmptyContextAreInvalid() {
        var value = KeywordRule()
        value.title = "Sports"
        value.words = [.init(text: "Cup"), .init(text: " cup ")]
        #expect(!value.valid)
        value.words.removeLast()
        #expect(value.valid)
        value.contexts.removeAll()
        #expect(!value.valid)
    }
}

/// Answers each operation with the JSON that `body` gives for its name.
private struct RoutedTransport: ClientTransport {
    let body: @Sendable (String) -> Data

    func send(_ request: HTTPRequest, body _: HTTPBody?, baseURL: URL, operationID: String) async throws
        -> (HTTPResponse, HTTPBody?)
    {
        (HTTPResponse(status: .ok, headerFields: [.contentType: "application/json"]), HTTPBody(body(operationID)))
    }
}

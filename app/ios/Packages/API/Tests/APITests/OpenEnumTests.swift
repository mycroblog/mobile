import Domain
import Foundation
import GeneratedAPI
import Testing

@testable import API

/// A newer server adds values to its enums. One that this version does not know must not fail the answer around it.
struct OpenEnumTests {
    private func client(_ json: String) -> APIClient {
        APIClient(
            origin: URL(string: "https://example.org")!,
            transport: StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8)))
    }

    @Test func aNotificationOfAnUnknownTypeKeepsThePage() async throws {
        let page = try await client(
            """
            {"items":[
            {"id":"one","type":"from_the_future","read":false,"created_at":"2026-04-01T00:00:00Z"},
            {"id":"two","type":"follow","read":false,"created_at":"2026-04-01T00:00:00Z"}
            ],"next_cursor":"next"}
            """
        ).notifications()
        #expect(page.items.map { NotificationKind(name: $0.kind) } == [.unknown, .follow])
        #expect(page.nextCursor == "next")
    }

    @Test func aPostWithUnknownValuesIsShownToAsFewAsPossible() throws {
        let known = String(decoding: try SharedFixture.data("thread/status.json"), as: UTF8.self)
        let json = known.replacing(#/"visibility"\s*:\s*"\w+"/#, with: #""visibility":"from_the_future""#)
        #expect(json != known)
        let page = try PostPage(decodingJSON: Data(#"{"items":[\#(json)]}"#.utf8))
        #expect(page.posts.first?.visibility == .direct)
    }

    @Test func anEmojiRequestInAnUnknownStateIsLeftOut() async throws {
        func request(_ id: String, _ state: String) -> String {
            """
            {"id":"\(id)","kind":"create","shortcode":"cat","url":"https://example.org/cat.png",
            "static_url":"https://example.org/cat.png","state":"\(state)","created_at":"2026-04-01T00:00:00Z"}
            """
        }
        let page = try await client(#"{"items":[\#(request("one", "paused")),\#(request("two", "pending"))]}"#)
            .emojiRequests(cursor: nil)
        #expect(page.items.map(\.id) == ["two"])
    }

    @Test func theUnknownValueIsNeverSent() {
        let unknown = Components.Schemas.Visibility.unrecognized.rawValue
        #expect(Components.Schemas.Visibility(known: unknown) == nil)
        #expect(Components.Schemas.Visibility(known: "public")?.rawValue == "public")
    }
}

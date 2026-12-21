import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

struct DraftTests {
    let origin = URL(string: "https://example.org")!

    @Test func draftsRetainTheETagAndExistingCoverForReplacement() async throws {
        let body = Data(
            """
            {"id":"draft","created_at":"2026-04-01T00:00:00Z","updated_at":"2026-04-01T00:00:01Z",
            "text":"# Markdown","spoiler_text":"","sensitive":true,"visibility":"private","media":[],
            "article":{"title":"Notes","summary":"Day 1","cover":{"id":"cover","description":"Photo"},"tags":["trip"],"images":[]}}
            """.utf8)
        let transport = StubTransport {
            var fields = HTTPFields()
            fields[.contentType] = "application/json"
            fields[.eTag] = #""version""#
            return (HTTPResponse(status: .ok, headerFields: fields), HTTPBody(body))
        }
        let client = APIClient(origin: origin, transport: transport)
        var draft = try await client.serverDraft("draft").draft
        #expect(draft.visibility == .private)
        #expect(draft.article?.hashtags == ["trip"])
        #expect(draft.savedMedia?.first?.id == "cover")
        #expect(draft.sensitive)
        draft.article?.summary = "Edited"
        let id = try await client.saveDraft(draft, mediaIDs: [], key: "same")
        #expect(id == "draft")
        #expect(transport.sent.last?.request.headerFields[.ifMatch] == #""version""#)
        #expect(transport.sent.map(\.operationID) == ["getDraft", "updateDraft"])
    }

    @Test func articlePreviewUsesRenderedBodyAndServerLimits() async throws {
        let body = Data(
            #"{"content":"<p>Rendered</p>","summary":"Intro","summary_from_body":true,"bytes":20,"max_bytes":10,"images":1,"max_images":5}"#
                .utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        var draft = PostDraft()
        draft.article = ArticleDraft()
        draft.text = "**Rendered**"
        let preview = try await client.preview(draft)
        #expect(!preview.content.isEmpty)
        #expect(preview.bytes > preview.maxBytes)
        #expect(preview.summary == "Intro")
    }

    @Test func aServerDraftRequiresAnETagAndAnEventPostCannotBeScheduled() async throws {
        let transport = StubTransport(status: .noContent, contentType: nil, body: nil)
        let client = APIClient(origin: origin, transport: transport)
        var draft = PostDraft()
        draft.serverID = "draft"
        await #expect(throws: TimelineLoadError.self) { try await client.saveDraft(draft, mediaIDs: [], key: "key") }
        draft.serverID = nil
        draft.eventID = "event"
        await #expect(throws: TimelineLoadError.self) { try await client.saveDraft(draft, mediaIDs: [], key: "key") }
        #expect(transport.sent.isEmpty)
    }
}

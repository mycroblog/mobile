import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

struct DraftTests {
    let origin = URL(string: "https://example.org")!

    @Test func onlyUnattachedMediaCanHaveTheirFocusChanged() async throws {
        let transport = StubTransport(failingWith: URLError(.notConnectedToInternet))
        let client = APIClient(origin: origin, transport: transport)
        var draft = PostDraft()
        draft.text = "Image"
        var saved = SavedMedia(id: "image", description: "Edited")
        saved.focus = AttachmentFocus()
        saved.focus?.x = 0.5
        draft.savedMedia = [saved]
        _ = try? await client.createStatus(draft, mediaIDs: [], key: "first")
        saved.fromPost = true
        draft.savedMedia = [saved]
        _ = try? await client.createStatus(draft, mediaIDs: [], key: "second")
        #expect(transport.sent.map(\.operationID) == ["updateMedia", "createStatus"])
        #expect(transport.sent.first?.request.path?.hasSuffix("/media/image") == true)
    }

    @Test func aShareLinkIsScopedAndUsesTheLastValueAndReplyPrecedence() throws {
        let url = URL(
            string:
                "https://example.org/share?text=ignore&title=Hello&text=Hello+there&url=https%3A%2F%2Fa.test&renoteId=q&replyId=r&visibility=hidden"
        )!
        let link = try #require(SharedLink(url, for: origin))
        #expect(link.text == "Hello there\nhttps://a.test")
        #expect(link.target == "r")
        #expect(link.isReply)
        #expect(!link.isURI)
        #expect(link.visibility == nil)
        #expect(SharedLink(url, for: URL(string: "https://other.org")!) == nil)
    }

    @Test func customEmojiRetainAliasesCategoryAndStaticImage() async throws {
        let transport = ThreadRequestTests.answer(
            .ok,
            body: """
                {"items":[{"shortcode":"cat","aliases":["kitten"],"category":"Pets","url":"https://example.org/a.gif","static_url":"https://example.org/a.png"}]}
                """)
        let result = try await APIClient(origin: origin, transport: transport).composerEmojis()
        #expect(result.first?.aliases == ["kitten"])
        #expect(result.first?.category == "Pets")
        #expect(result.first?.image?.lastPathComponent == "a.gif")
        #expect(result.first?.staticImage?.lastPathComponent == "a.png")
    }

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

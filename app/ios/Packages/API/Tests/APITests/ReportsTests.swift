import API
import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

struct ReportsTests {
    @Test func authorCanBoostTheirFollowersOnlyPost() throws {
        let data = try SharedFixture.data("thread/status.json")
        var json = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        json["visibility"] = "private"
        json["boosted"] = false
        let decoded = try PostPage(decodingStatusJSON: JSONSerialization.data(withJSONObject: json))
        var post = try #require(decoded.items.first?.post)
        #expect(post.canBoost(by: post.accountID))
        #expect(!post.canBoost(by: "someone-else"))
        post.eventID = "board"
        #expect(!post.canBoost(by: post.accountID))
    }

    @Test func foldedBoostHasANeutralLabelWithoutTheContentWarning() throws {
        let data = try SharedFixture.data("thread/status.json")
        let original = try #require(try PostPage(decodingStatusJSON: data).items.first)
        var post = original.post
        post.contentWarning = [.init(content: .text("Private warning"))]
        var boost = Post(id: "boost", accountID: original.author.id, boostOf: post.id, createdAt: .now, content: [])
        boost.filterTitles = ["Sports", "News"]
        let item = try #require(
            TimelineItem(
                id: boost.id, posts: [boost.id: boost, post.id: post],
                accounts: [original.author.id: original.author]))
        #expect(item.post.filterLabel == "Sports, News")
        #expect(item.isContentHidden && item.isMediaHidden)
        #expect(post.filterLabel == nil)
    }

    @Test func remoteReportIncludesOnlyExplicitEvidence() async throws {
        let data = try SharedFixture.data("thread/status.json")
        let item = try #require(try PostPage(decodingStatusJSON: data).items.first)
        var remote = item.author
        remote.handle = "@sample@remote.example"
        var draft = ReportDraft(.person(remote), post: item.post)
        #expect(!draft.forward)
        draft.reason = .violation
        #expect(!draft.valid)
        draft.rules = ["rule"]
        draft.forward = true
        let client = APIClient(origin: ThreadRequestTests.origin, transport: Recorder(report: draft))
        try await client.report(draft, key: "report")
        draft.comment = String(repeating: "x", count: 1001)
        #expect(!draft.valid)
        var local = ReportDraft(.person(item.author))
        local.forward = true
        #expect(!local.valid)
    }

    @Test func eventsAndVoiceNeverForwardReportsOrAttachPosts() async throws {
        let targets: [ReportTarget] = [
            .voice(host: "host", id: "room", title: "Title"),
            .event(organizer: "owner", id: "event", title: "Title"),
        ]
        for target in targets {
            var draft = ReportDraft(target)
            let client = APIClient(origin: ThreadRequestTests.origin, transport: Recorder(report: draft))
            try await client.report(draft, key: "report")
            draft.forward = true
            #expect(!draft.valid)
            draft.forward = false
            draft.posts = ["post"]
            #expect(!draft.valid)
        }
    }

    private struct Recorder: ClientTransport {
        let report: ReportDraft
        func send(_ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String) async throws
            -> (HTTPResponse, HTTPBody?)
        {
            #expect(operationID == "createReport")
            let data = try await Data(collecting: #require(body), upTo: 100_000)
            let payload = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
            #expect(payload["account_id"] as? String == report.target.accountID)
            #expect(payload["category"] as? String == report.reason.rawValue)
            #expect(payload["forward"] as? Bool == report.forward)
            switch report.target {
            case .person:
                #expect(payload["status_ids"] as? [String] == report.posts.sorted())
                #expect(payload["rule_ids"] as? [String] == ["rule"])
            case .event, .voice:
                #expect(payload["status_ids"] == nil)
                #expect(payload["rule_ids"] == nil)
                #expect(payload["event_id"] as? String == (report.target.accountID == "owner" ? "event" : nil))
                #expect(payload["voice_room_id"] as? String == (report.target.accountID == "host" ? "room" : nil))
            }
            let value = """
                {"id":"report","category":"other","comment":"","forwarded":false,"filed_at":"2026-01-01T12:00:00Z",
                "status_ids":[],"rule_ids":[],"state":"open"}
                """
            return (
                HTTPResponse(status: .created, headerFields: [.contentType: "application/json"]),
                HTTPBody(Data(value.utf8))
            )
        }
    }
}

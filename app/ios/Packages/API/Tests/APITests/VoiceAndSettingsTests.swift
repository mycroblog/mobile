import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct VoiceAndSettingsTests {
    private let origin = URL(string: "https://example.org")!

    @Test func hostedRoomHistoryIncludesClosingTimeAndReason() async throws {
        let body = Data(
            """
            {"items":[
                {"id":"one","name":"Open","opened_at":"2026-01-01T04:00:00Z"},
                {"id":"two","name":"Past","opened_at":"2026-01-01T01:00:00Z",
                 "ended_at":"2026-01-01T02:00:00Z","end_reason":"time_limit"}
            ]}
            """.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let page = try await client.rooms(history: true, tag: "", cursor: nil)
        #expect(page.entries.map(\.available) == [true, false])
        #expect(page.entries.first?.endedAt == nil)
        #expect(page.entries.last?.endedAt != nil)
        #expect(page.entries.last?.endReason == "time_limit")
    }

    @Test func voiceFramesStopCaptureOnRemovalAndIgnoreFutureEvents() throws {
        let frame = TimelineStreamFrame(kind: "mic", data: try SharedFixture.data("voice/mic.json"))
        guard case .mic("aurora", true) = try frame.voiceEvent() else {
            Issue.record("Missing microphone state")
            return
        }
        for kind in ["removed", "ended", "replaced"] {
            guard case .closed = try TimelineStreamFrame(kind: kind, data: Data()).voiceEvent() else {
                Issue.record("Session should close")
                return
            }
        }
        let future = TimelineStreamFrame(kind: "future-event", data: Data())
        #expect(try future.voiceEvent() == nil)
    }

    @Test func closedRoomsNeedNoHostOrName() async throws {
        let body = Data(#"{"id":"room","state":"ended"}"#.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let summary = try await APIClient(origin: origin, transport: transport).roomSummary("room")
        #expect(!summary.available)
        #expect(summary.title.isEmpty)
        #expect(summary.subtitle.isEmpty)
    }

    @Test func policyEditsUseTheAccountScopedEndpoint() async throws {
        let body = Data(
            """
            {"not_following":"filter","not_follower":"accept","new_account":"drop",
            "unsolicited_private_mention":"filter","limited_account":"filter"}
            """.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let page = try await client.page(.requests, cursor: nil)
        let item = try #require(page.items.first { $0.target == "new" })
        #expect(item.detail == "drop")
        try await client.apply(.requests, target: item.target, action: .choose, input: "accept")
        #expect(transport.sent.map(\.operationID) == ["getNotificationPolicy", "updateNotificationPolicy"])
        #expect(transport.sent.last?.request.headerFields[.init("Idempotency-Key")!] != nil)
    }
}

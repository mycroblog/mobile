import API
import Domain
import Foundation
import Testing

struct TimelineStreamTests {
    struct Cases: Decodable {
        struct Event: Decodable {
            let wire: String
            let kind: String
            let id: String?
        }

        struct Heartbeat: Decodable {
            let elapsedSeconds: Int
            let expired: Bool
        }

        struct Retry: Decodable {
            let status: Int
            let retryAfter: String
            let minimumSeconds: Int
        }

        let events: [Event]
        let heartbeat: [Heartbeat]
        let retry: [Retry]
    }

    @Test func sharedStreamCases() throws {
        let cases = try SharedFixture.decode(Cases.self, from: "streaming/cases.json")
        struct Payload: Decodable { let id: String }
        var parser = TimelineStreamParser()
        for example in cases.events {
            let frames = try example.wire.utf8.compactMap { try parser.consume($0) }
            #expect(frames.count == 1)
            let frame = try #require(frames.first)
            #expect(frame.kind == example.kind)
            if let id = example.id {
                let payload = try JSONDecoder().decode(Payload.self, from: frame.data)
                #expect(payload.id == id)
                if example.kind == "delete" {
                    guard case .delete(let deleted) = try frame.event() else {
                        Issue.record("Expected a deletion")
                        continue
                    }
                    #expect(deleted == id)
                }
            } else {
                let event = try frame.event()
                #expect(event == nil)
            }
        }
        for example in cases.heartbeat {
            #expect(TimelineStreamPolicy.expired(after: .seconds(example.elapsedSeconds)) == example.expired)
        }
        for example in cases.retry {
            let wait = TimelineStreamPolicy.delay(attempt: 0, status: example.status, retryAfter: example.retryAfter)
            #expect(wait >= .seconds(example.minimumSeconds))
        }
    }

    @Test func postsAndEditsDecodeLikeTheSamePostOnTheThread() throws {
        let data = try SharedFixture.data("thread/status.json")
        let expected = try PostPage(decodingStatusJSON: data)
        let json = String(decoding: data, as: UTF8.self)
        let fields = json.split(separator: "\n").map { "data: " + $0 }.joined(separator: "\r")
        let wire = "\u{FEFF}event: update\r\(fields)\r\revent: status_update\r\(fields)\r\r"
        var parser = TimelineStreamParser()
        let events = try wire.utf8.compactMap { try parser.consume($0)?.event() }
        #expect(events.count == 2)
        guard case .update(let post) = events.first, case .edit(let edit) = events.last else {
            Issue.record("Expected a post and its edit")
            return
        }
        #expect(post == expected)
        #expect(edit == expected)
    }

    @Test func accountEventsReachTheirOwnFeeds() throws {
        let status = try JSONSerialization.jsonObject(with: SharedFixture.data("thread/status.json"))
        var parser = TimelineStreamParser()
        func event(_ name: String, _ object: [String: Any]) throws -> TimelineEvent {
            let data = try JSONSerialization.data(withJSONObject: object)
            let wire = "event: \(name)\ndata: \(String(decoding: data, as: UTF8.self))\n\n"
            let events = try wire.utf8.compactMap { try parser.consume($0)?.event() }
            return try #require(events.first)
        }
        let chat: [String: Any] = ["id": "chat", "accounts": [], "last_status": status, "unread": false]
        guard case .social(.conversations, let chats) = try event("conversation", chat),
            case .conversation(let conversation) = chats.entries.first,
            case .social(.list("friends"), let posts) = try event(
                "list_update", ["list_id": "friends", "status": status]),
            case .refresh(.notificationRequests) = try event(
                "notification_requests", ["accounts_count": 0, "notifications_count": 0]),
            case .refresh(.announcements) = try event("announcement", ["id": "news"]),
            case .refresh(.announcements) = try event("announcement_removed", ["id": "news"])
        else {
            Issue.record("Lost an account event")
            return
        }
        #expect(!conversation.unread)
        #expect(posts.entries.first?.id == conversation.latest.id)
    }

    @Test func anonymousReadersDoNotOpenStreams() async {
        let client = APIClient(origin: URL(string: "https://example.invalid")!)
        await #expect(throws: AuthenticationError.signedOut) {
            try await client.stream(.local) { _ in Issue.record("Anonymous stream connected") }
        }
    }
}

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

    @Test func anonymousReadersDoNotOpenStreams() async {
        let client = APIClient(origin: URL(string: "https://example.invalid")!)
        await #expect(throws: AuthenticationError.signedOut) {
            try await client.stream(.local) { _ in Issue.record("Anonymous stream connected") }
        }
    }
}

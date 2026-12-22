import API
import Domain
import Foundation
import GeneratedAPI
import HTTPTypes
import Testing

struct EventAPITests {
    let origin = URL(string: "https://example.org")!

    @Test func theCalendarUsesTheServerFileWithoutReconstructingPrivatePlaces() async throws {
        let bytes = Data("BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n".utf8)
        let transport = StubTransport(status: .ok, contentType: "text/calendar", body: bytes)
        let file = try await APIClient(origin: origin, transport: transport).calendarFile("id")
        #expect(file == bytes)
        #expect(transport.sent.first?.request.path?.hasSuffix("/events/id/calendar.ics") == true)
    }

    @Test func anEventUsesOnlyThePlacesTheServerDiscloses() async throws {
        let status = try JSONSerialization.jsonObject(with: SharedFixture.data("thread/status.json"))
        let author = try #require((status as? [String: Any])?["account"])
        let data = try JSONSerialization.data(withJSONObject: author)
        let account = String(decoding: data, as: UTF8.self)
        let json = """
            {"items":[{"id":"event","organizer":\(account),"coorganizers":[],"title":"Book Club","description":"",
            "visibility":"invited","time_zone":"Asia/Tokyo","place_disclosure":"approved","capacity":12,
            "board_writers":"coorganizers","attendee_approval":"manual","places":[],"hidden_places":["physical","url"],
            "starts_at":"2030-05-02T03:04:05Z","ends_at":"2030-05-02T04:04:05Z","state":"scheduled","going_count":1,
            "created_at":"2026-05-02T03:04:05Z","revised_at":"2026-05-02T03:04:05Z","revision_count":1,
            "viewer":{"organizer":false,"coorganizer":false,"invited":true,"approved":false,"answer":"maybe",
            "board":{"readable":true,"writable":false}}}],"next_cursor":"next"}
            """
        let transport = StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8))
        let client = APIClient(origin: origin, transport: transport)
        let list = try await client.events(organizer: "organizer", cursor: nil)
        let event = try #require(list.items.first)
        #expect(list.cursor == "next")
        #expect(event.settings.places.isEmpty)
        #expect(event.hiddenPlaces == [.physical, .url])
        #expect(event.answer == .maybe)
        #expect(event.invited)
        #expect(!event.editable)
        #expect(event.canReadBoard && !event.canWriteBoard)
    }

    @Test func anEditSendsOnlyWhatChanged() throws {
        var base = EventDraft(schedule: .unchanged)
        base.title = "Book Club"
        base.details = "Bring a book"
        var draft = base
        draft.title = "Reading Club"
        draft.audience = .followers
        func body(organizer: Bool) throws -> [String: String] {
            let update = try Components.Schemas.EventUpdate(draft, base: base, organizer: organizer)
            return try JSONDecoder().decode([String: String].self, from: JSONEncoder().encode(update))
        }
        #expect(try body(organizer: false) == ["title": "Reading Club"])
        #expect(try body(organizer: true) == ["title": "Reading Club", "visibility": "followers"])
    }

    @Test func aBoardDraftNeverGoesToAnOrdinaryTimelineOrAnotherEvent() async {
        let transport = StubTransport(failingWith: URLError(.notConnectedToInternet))
        let client = APIClient(origin: origin, transport: transport)
        var draft = PostDraft(replyTo: "parent")
        draft.eventID = "event"
        draft.text = "Private"
        await #expect(throws: TimelineLoadError.invalidAnswer) {
            try await client.createStatus(draft, mediaIDs: [], key: "key")
        }
        await #expect(throws: TimelineLoadError.invalidAnswer) {
            try await client.postToBoard("other", draft: draft, mediaIDs: [], key: "key")
        }
        #expect(transport.sent.isEmpty)
        await #expect(throws: TimelineLoadError.unreachable) {
            try await client.postToBoard("event", draft: draft, mediaIDs: [], key: "key")
        }
        #expect(transport.sent.map(\.operationID) == ["postToEventBoard"])
    }
}

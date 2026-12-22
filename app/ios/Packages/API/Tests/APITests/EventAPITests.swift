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

    private func account() throws -> String {
        let status = try JSONSerialization.jsonObject(with: SharedFixture.data("thread/status.json"))
        let author = try #require((status as? [String: Any])?["account"])
        let data = try JSONSerialization.data(withJSONObject: author)
        return String(decoding: data, as: UTF8.self)
    }

    @Test func anEventUsesOnlyThePlacesTheServerDiscloses() async throws {
        let account = try account()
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
        let list = try await client.events(organizer: "organizer", ended: false, cursor: nil)
        let event = try #require(list.items.first)
        #expect(list.cursor == "next")
        #expect(event.settings.places.isEmpty)
        #expect(event.hiddenPlaces == [.physical, .url])
        #expect(event.answer == .maybe)
        #expect(event.invited)
        #expect(!event.editable)
        #expect(event.canReadBoard && !event.canWriteBoard)
    }

    private func event(_ id: String, start: String, state: String = "scheduled") throws -> String {
        """
        {"id":"\(id)","organizer":\(try account()),"coorganizers":[],"title":"Book Club","description":"",
        "visibility":"public","time_zone":"Asia/Tokyo","place_disclosure":"viewers","capacity":0,
        "board_writers":"readers","attendee_approval":"automatic","places":[{"kind":"moon"}],"hidden_places":[],
        "starts_at":"\(start)","ends_at":"\(start)","state":"\(state)","going_count":1,
        "created_at":"2026-05-02T03:04:05Z","revised_at":"2026-05-02T03:04:05Z","revision_count":0,
        "viewer":{"organizer":false,"coorganizer":false,"invited":false,"approved":false,
        "board":{"readable":true,"writable":false}}}
        """
    }

    private func events(_ items: [String], ended: Bool) async throws -> (ItemsPage<EventInfo>, StubTransport) {
        let json = #"{"items":[\#(items.joined(separator: ","))],"next_cursor":"next"}"#
        let transport = StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8))
        let client = APIClient(origin: origin, transport: transport)
        return (try await client.events(organizer: nil, ended: ended, cursor: nil), transport)
    }

    @Test func theEndedEventsAreAskedForAndAnOlderServerHasNone() async throws {
        let (past, transport) = try await events([try event("past", start: "2020-01-01T00:00:00Z")], ended: true)
        #expect(past.items.map(\.id) == ["past"] && past.cursor == "next")
        #expect(transport.sent.first?.request.path?.contains("ended=true") == true)
        let (older, _) = try await events([try event("next", start: "2099-01-01T00:00:00Z")], ended: true)
        #expect(older.items.isEmpty && older.cursor == nil)
    }

    @Test func anEventWithAnUnknownValueDoesNotFailThePage() async throws {
        let start = "2099-01-01T00:00:00Z"
        let (page, _) = try await events(
            [try event("one", start: start), try event("two", start: start, state: "postponed")], ended: false)
        #expect(page.items.map(\.id) == ["one"] && page.cursor == "next")
        #expect(page.items.first?.settings.places.isEmpty == true)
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

import API
import AppData
import Domain
import Foundation
import XCTest

extension AccountIntegrationTests {
    func testEventPollInvitationAttendanceBoardAndCalendar() async throws {
        let manager = manager()
        let (organizer, _) = try await signedIn(to: manager, person: "layla")
        let (guest, _) = try await signedIn(to: manager, person: "ren")
        let host = try XCTUnwrap(manager.eventService(for: organizer))
        let participant = try XCTUnwrap(manager.eventService(for: guest) as? APIClient)
        let date = EventTime(start: Date.now.addingTimeInterval(86400))
        var draft = EventDraft(schedule: .poll([date]))
        draft.title = "Event \(UUID().uuidString)"
        draft.audience = .invited
        draft.writers = .readers
        let event = try await host.createEvent(draft, key: UUID().uuidString)
        do {
            XCTAssertEqual(event.state, .unscheduled)
            _ = try await host.changeEvent(event.id, .invite(guest.accountID), key: UUID().uuidString)
            let invitations = try await host.eventPeople(event.id, list: .invitations, cursor: nil)
            XCTAssertTrue(invitations.items.contains { $0.id == guest.accountID })
            let candidates = try await participant.candidates(event.id)
            let slot = try XCTUnwrap(candidates.first)
            _ = try await participant.changeEvent(event.id, .vote(slot.id, .yes), key: UUID().uuidString)
            let votes = try await host.eventPeople(
                event.id, list: .ballots(candidate: slot.id, filter: .yes), cursor: nil)
            XCTAssertTrue(votes.items.contains { $0.id == guest.accountID })
            let confirmed = try await host.changeEvent(event.id, .confirm(slot.id), key: UUID().uuidString)
            XCTAssertEqual(confirmed?.state, .scheduled)
            let response = try await participant.changeEvent(event.id, .answer(.going), key: UUID().uuidString)
            XCTAssertTrue(response?.canReadBoard == true)
            _ = try await host.changeEvent(event.id, .approval(guest.accountID, enabled: true), key: UUID().uuidString)
            let attendees = try await host.eventPeople(event.id, list: .attendees, cursor: nil)
            XCTAssertTrue(attendees.items.contains { $0.id == guest.accountID && $0.approved })
            var post = PostDraft()
            post.eventID = event.id
            post.text = "On the board"
            _ = try await participant.postToBoard(event.id, draft: post, mediaIDs: [], key: UUID().uuidString)
            let page = try await host.board(event.id, cursor: nil)
            XCTAssertEqual(page.items.first?.post.eventID, event.id)
            let file = try await participant.calendarFile(event.id)
            XCTAssertTrue(String(decoding: file, as: UTF8.self).contains("BEGIN:VEVENT"))
        } catch {
            _ = try? await host.changeEvent(event.id, .cancel(""), key: UUID().uuidString)
            throw error
        }
        let cancelled = try await host.changeEvent(event.id, .cancel(""), key: UUID().uuidString)
        XCTAssertEqual(cancelled?.state, .canceled)
    }
}

import API
import AppData
import Domain
import Foundation
import XCTest

extension AccountIntegrationTests {
    func testVoiceHostAndListenerSessions() async throws {
        let manager = manager()
        let (organizer, _) = try await signedIn(to: manager, person: "hana")
        let (guest, _) = try await signedIn(to: manager, person: "ren")
        let host = try XCTUnwrap(manager.voiceService(for: organizer))
        let listener = try XCTUnwrap(manager.voiceService(for: guest))
        var options = RoomOptions()
        options.name = "Test \(UUID().uuidString.prefix(10))"
        options.capacity = 4
        let opened = try await host.startRoom(options)
        let id = opened.room.id
        do {
            let lobby = try await listener.rooms(history: false, tag: "", cursor: nil)
            XCTAssertTrue(lobby.entries.contains { $0.id == id })
            options.description = "Music"
            _ = try await host.editRoom(id, options: options)
            let joined = try await listener.joinRoom(id)
            XCTAssertEqual(joined.room.options.description, options.description)
            XCTAssertFalse(joined.grant.json.isEmpty)
            try await listener.heartbeat(id, session: joined.session)
            let choices = try await host.composerEmojis()
            let emoji = try XCTUnwrap(choices.first)
            _ = try await host.perform(.react(emoji.code), in: id)
            _ = try await listener.perform(.raiseHand, in: id)
            _ = try await host.perform(.grant(guest.accountID), in: id)
            _ = try await listener.perform(.speak, in: id)
            let live = try await host.room(id)
            XCTAssertTrue(live.people.contains { $0.id == guest.accountID && $0.speaker })
            try await listener.mic(id, session: joined.session, on: true)
            try await listener.mic(id, session: joined.session, on: false)
            _ = try await listener.perform(.listen, in: id)
            let replacement = try await listener.joinRoom(id)
            try await listener.leaveRoom(id, session: joined.session, next: nil)
            try await listener.heartbeat(id, session: replacement.session)
            try await listener.leaveRoom(id, session: replacement.session, next: nil)
            let alone = try await host.room(id)
            XCTAssertEqual(alone.count, 1)
        } catch {
            _ = try? await host.perform(.end, in: id)
            throw error
        }
        _ = try await host.perform(.end, in: id)
        let summary = try await listener.roomSummary(id)
        XCTAssertFalse(summary.available)
        let history = try await host.rooms(history: true, tag: "", cursor: nil)
        XCTAssertTrue(history.entries.contains { $0.id == id && !$0.available })
    }
}

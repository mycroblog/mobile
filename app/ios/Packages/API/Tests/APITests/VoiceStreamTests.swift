import API
import Domain
import Foundation
import Testing

struct VoiceStreamTests {
    @Test func theFirstRoomStateAndSignalsSurviveStreamParsing() throws {
        let room = String(decoding: try SharedFixture.data("voice/state.json"), as: UTF8.self)
        let fields = room.split(separator: "\n").map { "data: " + $0 }.joined(separator: "\r\n")
        let signal = #"{"kind":"restart","from":"other-session"}"#
        let wire =
            ": connected\r\n\r\nevent: state\r\n\(fields)\r\n\r\n"
            + ": heartbeat\n\nevent: signal\ndata: \(signal)\n\n"
        var parser = TimelineStreamParser()
        let frames = try wire.utf8.compactMap { try parser.consume($0) }
        #expect(frames.map(\.kind) == ["unknown", "heartbeat", "unknown"])
        let events = try frames.compactMap { try $0.voiceEvent() }
        try #require(events.count == 2)
        guard case .state(let state) = events[0], case .signal(let message) = events[1] else {
            Issue.record("Expected initial room state followed by signaling")
            return
        }
        #expect(state.people.first?.session == "room-session")
        #expect(state.people.first?.id == state.host.id)
        #expect(state.people.first?.speaker == true)
        #expect(message == signal)
    }

    @Test func aStateTellsTheMicrophonesOnlyWhenTheServerDoes() throws {
        let room = String(decoding: try SharedFixture.data("voice/state.json"), as: UTF8.self)
        func microphone(_ json: String) throws -> Bool? {
            var parser = TimelineStreamParser()
            let wire = "event: state\ndata: " + json.replacingOccurrences(of: "\n", with: " ") + "\n\n"
            let event = try wire.utf8.compactMap { try parser.consume($0)?.voiceEvent() }.first
            guard case .state(let state) = event else { throw CancellationError() }
            return try #require(state.people.first).microphone
        }
        #expect(try microphone(room) == nil)
        for on in [true, false] {
            let told = room.replacingOccurrences(of: #""session":"#, with: #""microphone_on": \#(on), "session":"#)
            #expect(try microphone(told) == on)
        }
    }

    @Test func controlsAndSessionEndUseTheOriginalEventName() throws {
        var parser = TimelineStreamParser()
        func receive(_ name: String, _ data: String = "{}") throws -> VoiceEvent? {
            let wire = "event: \(name)\ndata: \(data)\n\n"
            return try wire.utf8.compactMap { try parser.consume($0)?.voiceEvent() }.first
        }
        let mic = String(decoding: try SharedFixture.data("voice/mic.json"), as: UTF8.self)
        guard case .mic("aurora", true) = try receive("mic", mic.trimmingCharacters(in: .newlines)),
            case .muted = try receive("muted"),
            case .reaction("aurora", ":wave_cat:") = try receive(
                "reaction", #"{"participant":"aurora","emoji":":wave_cat:"}"#),
            case .reaction("aurora", "🙌") = try receive("reaction", #"{"participant":"aurora","emoji":"🙌"}"#)
        else {
            Issue.record("Missing voice controls")
            return
        }
        for kind in ["removed", "ended", "replaced"] {
            guard case .closed = try receive(kind) else {
                Issue.record("Session should close on \(kind)")
                return
            }
        }
        #expect(try receive("future-event") == nil)
    }
}

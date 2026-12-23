import AVFAudio
import Foundation
import Testing

struct VoiceMediaTests {
    struct Fixture: Decodable {
        let grant: MediaGrant
        let sessions: [String: String]
        let blocked: [String]
        let speakers: [String]
        let candidate: MediaSignal
        let offer: MediaSignal

        func roster(_ session: String) -> VoiceRoster {
            VoiceRoster(session: session, sessions: sessions, blocked: blocked, speakers: speakers)
        }
    }

    let data: Fixture

    init() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .appendingPathComponent("../../../shared/fixtures/voice/media.json")
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        data = try decoder.decode(Fixture.self, from: Data(contentsOf: url))
    }

    @Test func onlyWhatAPersonWearsKeepsTheCallFromTheMicrophone() {
        #expect(!playsAloud([.headphones]) && !playsAloud([.bluetoothHFP]) && !playsAloud([.usbAudio]))
        #expect(playsAloud([.builtInSpeaker]) && playsAloud([.builtInReceiver]) && playsAloud([.airPlay]))
        #expect(playsAloud([.carAudio]) && playsAloud([.headphones, .HDMI]) && playsAloud([]))
    }

    @Test func onlyOneSideOffersAndListenersNeverConnectToEachOther() {
        let listener = data.roster("a")
        let speaker = data.roster("b")
        #expect(Set(listener.remotes.keys) == ["b"])
        #expect(Set(speaker.remotes.keys) == ["a", "d"])
        #expect(!listener.speaker)
        #expect(speaker.speaker)
        #expect(!listener.offers(to: "b"))
        #expect(speaker.offers(to: "a"))
        #expect(!speaker.offers(to: "d"))
        #expect(data.roster("d").offers(to: "b"))
        #expect(data.roster("unknown").remotes.isEmpty)
    }

    @Test func onlyLiveUnblockedSpeakersAreAudible() throws {
        let listener = data.roster("a")
        let tracks = try #require(data.offer.tracks)
        #expect(tracks.filter { listener.audible($0.participant) }.map(\.mid) == ["1"])
        #expect(!listener.hears("d"))
        #expect(!listener.audible(nil))
    }

    @Test func iceIsNestedJSONAndKeepsCandidateOrder() throws {
        let candidates = data.candidate.ice
        #expect(candidates.map(\.candidate) == ["candidate:one", "candidate:two"])
        let raw = try JSONEncoder().encode(#require(candidates.first))
        let message = MediaSignal(v: 1, type: "candidate", candidate: String(decoding: raw, as: UTF8.self))
        let encoded = try JSONEncoder().encode(message)
        let fields = try #require(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        #expect(Set(fields.keys) == ["v", "type", "candidate"])
        #expect(fields["candidate"] is String)
        #expect(message.ice.first?.sdpMLineIndex == 0)
    }

    @Test func grantRequiresSecureSocketAndPreservesSingleUseTicket() throws {
        #expect(data.grant.relayOnly)
        #expect(data.grant.iceServers.first?.urls.first == "turns:relay.example")
        let url = try data.grant.socketURL()
        let items = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        #expect(items.first { $0.name == "ticket" }?.value == "sample+ticket&x=2")
        #expect(items.first { $0.name == "channel" }?.value == "audio")
        #expect(url.absoluteString.contains("%2B"))
        let insecure = MediaGrant(
            kind: .sfu, iceServers: [], relayOnly: false, url: "ws://node.example", token: "sample")
        #expect(throws: VoiceFailure.self) { try insecure.socketURL() }
    }
}

struct VoiceAudioTests {
    @Test func listenersReceiveOnlyAfterActivationAndDoNotNeedMicrophonePermission() {
        var state = VoiceAudioGate()
        #expect(!state.output)
        #expect(!state.permitsMicrophone(speaker: true, authorized: true))
        state.activate(true)
        #expect(state.output)
        #expect(!state.permitsMicrophone(speaker: false, authorized: true))
        #expect(!state.permitsMicrophone(speaker: true, authorized: false))
        #expect(state.permitsMicrophone(speaker: true, authorized: true))
    }

    @Test func holdingAnInterruptedCallRequiresBothResumptionAndRelease() {
        var state = VoiceAudioGate()
        state.activate(true)
        state.interruption(began: true, shouldResume: false)
        state.interruption(began: false, shouldResume: false)
        #expect(!state.output)
        state.hold(true)
        state.interruption(began: false, shouldResume: true)
        #expect(!state.output)
        state.hold(false)
        #expect(state.output)
        state.activate(false)
        state.interruption(began: false, shouldResume: true)
        #expect(!state.output)
        #expect(!state.permitsMicrophone(speaker: true, authorized: true))
    }
}

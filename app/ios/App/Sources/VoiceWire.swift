import AVFAudio
import Foundation

nonisolated enum VoiceFailure: Error {
    case invalid
}

nonisolated struct MediaGrant: Decodable {
    enum Kind: String, Decodable {
        case sfu, p2p
    }

    struct Server: Decodable {
        let urls: [String]
        let username: String?
        let credential: String?
    }

    let kind: Kind
    let iceServers: [Server]
    let relayOnly: Bool
    let url: String?
    let token: String?

    static func parse(_ json: String) throws -> Self {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let grant = try decoder.decode(Self.self, from: Data(json.utf8))
        guard grant.iceServers.allSatisfy({ !$0.urls.isEmpty && !$0.urls.contains("") }) else {
            throw VoiceFailure.invalid
        }
        return grant
    }

    func socketURL() throws -> URL {
        guard let url, var node = URLComponents(string: url), node.scheme == "wss", node.host?.isEmpty == false,
            node.user == nil, node.password == nil, node.fragment == nil, let token, !token.isEmpty
        else { throw VoiceFailure.invalid }
        let query = (node.queryItems ?? []).filter { $0.name != "ticket" }
        node.queryItems = query + [URLQueryItem(name: "ticket", value: token)]
        node.percentEncodedQuery = node.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let result = node.url else { throw VoiceFailure.invalid }
        return result
    }
}

nonisolated struct MediaCandidate: Codable {
    let candidate: String
    let sdpMid: String?
    let sdpMLineIndex: Int32?
    let usernameFragment: String?
}

/// SFU frames use v/type. Session signals use kind and either from or session/to.
nonisolated struct MediaSignal: Codable {
    struct Track: Codable {
        let mid: String
        let participant: String
    }

    var from: String?
    var kind: String?
    var v: Int?
    var type: String?
    var code: String?
    var tracks: [Track]?
    var participants: [String]?
    var sdp: String?
    var candidate: String?
    var candidates: [String]?
    var session: String?
    var to: String?

    var ice: [MediaCandidate] {
        let values = candidates ?? [candidate].compactMap { $0 }
        return values.prefix(32).compactMap {
            guard let value = try? JSONDecoder().decode(MediaCandidate.self, from: Data($0.utf8)),
                value.candidate.hasPrefix("candidate:"), !value.candidate.contains(where: \.isNewline),
                value.sdpMLineIndex ?? 0 >= 0
            else { return nil }
            return value
        }
    }
}

nonisolated struct VoiceRoster {
    let session: String
    var sessions: [String: String] = [:]
    var blocked: [String] = []
    var speakers: [String] = []

    var speaker: Bool { sessions[session].map(speakers.contains) == true }

    var remotes: [String: String] {
        guard sessions[session] != nil else { return [:] }
        return sessions.filter { id, account in
            id != session && !blocked.contains(account) && (speaker || speakers.contains(account))
        }
    }

    func offers(to remote: String) -> Bool { session > remote }

    func audible(_ account: String?) -> Bool {
        guard let account else { return false }
        return speakers.contains(account) && !blocked.contains(account) && remotes.values.contains(account)
    }

    func hears(_ remote: String) -> Bool { audible(sessions[remote]) }
}

/// The provider controls activation and hold independently of audio interruptions. The room can
/// receive audio without permission to record. Restoring output alone never requests capture.
nonisolated struct VoiceAudioGate {
    private var active = false
    private var interrupted = false
    private(set) var held = false
    var output: Bool { active && !interrupted && !held }

    mutating func activate(_ active: Bool) {
        self.active = active
        if active { interrupted = false }
    }

    mutating func hold(_ value: Bool) { held = value }

    mutating func interruption(began: Bool, shouldResume: Bool) {
        if began || shouldResume { interrupted = began }
    }

    func permitsMicrophone(speaker: Bool, authorized: Bool) -> Bool {
        output && speaker && authorized
    }
}

/// Whether the microphone can hear what plays through `outputs`. The system names how a device is connected, not what
/// it is: a speaker or a car over Bluetooth counts as headphones.
nonisolated func playsAloud(_ outputs: [AVAudioSession.Port]) -> Bool {
    let worn: Set<AVAudioSession.Port> = [.headphones, .bluetoothHFP, .bluetoothA2DP, .bluetoothLE, .usbAudio]
    return outputs.isEmpty || !worn.isSuperset(of: outputs)
}

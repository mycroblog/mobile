/// Audio for one join. Only the room controller authenticates REST calls. It passes the grant and
/// stream signals as JSON, and receives complete outgoing VoiceSignal documents.
@MainActor public protocol VoiceMedia: AnyObject {
    func start(name: String, session: String, grant: String, events: VoiceMediaEvents)
    func updateGrant(_ grant: String)
    /// Live sessions (including ours) mapped to account IDs. Both lists contain account IDs.
    func state(_ sessions: [String: String], blocked: [String], speakers: [String])
    func receive(_ signal: String)
    /// Returns whether capture is active. A refused unmute leaves the call listening.
    @discardableResult func microphone(_ enabled: Bool) -> Bool
    /// Takes the reader's choice, before the start and during the call.
    func process(_ processing: VoiceProcessing)
    func close()
}

/// What the audio of one join tells its call.
@MainActor public struct VoiceMediaEvents {
    public let send: @MainActor (String) -> Void
    public let renew: @MainActor () -> Void
    public let failed: @MainActor () -> Void
    public let setMuted: @MainActor (Bool) -> Void
    public let ended: @MainActor () -> Void
    /// Whether the network and the media node can be reached. It starts as reachable.
    public let reachable: @MainActor (Bool) -> Void
    /// The accounts that make sound now.
    public let talking: @MainActor (Set<String>) -> Void
    /// Whether others near the phone hear the call. It starts as true.
    public let aloud: @MainActor (Bool) -> Void

    public init(
        send: @escaping @MainActor (String) -> Void, renew: @escaping @MainActor () -> Void,
        failed: @escaping @MainActor () -> Void, setMuted: @escaping @MainActor (Bool) -> Void,
        ended: @escaping @MainActor () -> Void, reachable: @escaping @MainActor (Bool) -> Void,
        talking: @escaping @MainActor (Set<String>) -> Void, aloud: @escaping @MainActor (Bool) -> Void
    ) {
        self.send = send
        self.renew = renew
        self.failed = failed
        self.setMuted = setMuted
        self.ended = ended
        self.reachable = reachable
        self.talking = talking
        self.aloud = aloud
    }
}

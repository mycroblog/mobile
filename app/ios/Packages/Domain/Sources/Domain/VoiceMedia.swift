/// Audio for one join. Only the room controller authenticates REST calls. It passes the grant and
/// stream signals as JSON, and receives complete outgoing VoiceSignal documents.
@MainActor public protocol VoiceMedia: AnyObject {
    func start(
        name: String, session: String, grant: String, send: @escaping @MainActor (String) -> Void,
        renew: @escaping @MainActor () -> Void, failed: @escaping @MainActor () -> Void,
        setMuted: @escaping @MainActor (Bool) -> Void, ended: @escaping @MainActor () -> Void)
    func updateGrant(_ grant: String)
    /// Live sessions (including ours) mapped to account IDs. Both lists contain account IDs.
    func state(_ sessions: [String: String], blocked: [String], speakers: [String])
    func receive(_ signal: String)
    /// Returns whether capture is active. A refused unmute leaves the call listening.
    @discardableResult func microphone(_ enabled: Bool) -> Bool
    func close()
}

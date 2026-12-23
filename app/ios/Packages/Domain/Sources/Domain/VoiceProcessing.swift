/// What the phone does to the voice before it is sent. The reader chooses it for the device.
public struct VoiceProcessing: Equatable, Sendable {
    /// Raises a low voice and lowers a loud one.
    public var automaticVolume: Bool
    /// The system reduces noise and echo together or not at all.
    public var reduction: Bool

    public init(automaticVolume: Bool = true, reduction: Bool = true) {
        self.automaticVolume = automaticVolume
        self.reduction = reduction
    }

    /// What applies now. A call that plays aloud always reduces the echo: the others would hear themselves, and the
    /// person who caused it would not know.
    public func applied(aloud: Bool) -> VoiceProcessing {
        VoiceProcessing(automaticVolume: automaticVolume, reduction: reduction || aloud)
    }
}

import Domain
import Foundation
import Observation

/// Shared by all windows. Reserving before the request prevents two concurrent joins, including
/// across accounts. A screen can disappear without dropping the room, heartbeat or signaling tasks.
@Observable
final class VoiceCalls {
    private(set) var current: VoiceModel?
    /// The last call when it ended without the reader leaving it, until the reader has seen it or joins again.
    private(set) var interrupted: EndedCall?
    /// What the reader chose for the microphone on this device.
    private(set) var processing: VoiceProcessing
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        processing = VoiceProcessing(
            automaticVolume: defaults.object(forKey: Self.volumeKey) as? Bool ?? true,
            reduction: defaults.object(forKey: Self.reductionKey) as? Bool ?? true)
    }

    private static let volumeKey = "voice.automaticVolume"
    private static let reductionKey = "voice.reduction"

    func process(_ processing: VoiceProcessing) {
        self.processing = processing
        defaults.set(processing.automaticVolume, forKey: Self.volumeKey)
        defaults.set(processing.reduction, forKey: Self.reductionKey)
        current?.process(processing)
    }

    func reserve(_ model: VoiceModel) throws {
        guard current == nil else { throw TimelineLoadError.invalidAnswer }
        current = model
        interrupted = nil
    }

    func release(_ model: VoiceModel) {
        if current === model { current = nil }
    }

    func keepSignedIn(_ accounts: [SignedInAccount]) {
        if let interrupted, !accounts.contains(where: { $0.id == interrupted.accountID }) { self.interrupted = nil }
        guard let current, !accounts.contains(where: { $0.id == current.account.id && !$0.needsSignIn }) else { return }
        current.stop(notify: true)
    }

    func ended(_ call: EndedCall) { interrupted = call }
    func dismissInterrupted() { interrupted = nil }
}

struct EndedCall: Equatable {
    let accountID: String
    let room: RoomInfo
    let end: VoiceCallEnd
}

/// How a call ended.
enum VoiceCallEnd: Equatable {
    case left
    case closed(RoomClosure)
    /// The call broke, with the reason to show.
    case lost(String)
}

/// What a failed request of a call means for the call.
enum VoiceRequestFailure: Equatable {
    /// An outage: the same request may succeed later, after the seconds the server asks for.
    case outage(retryAfter: Int?)
    /// The server refuses this request alone.
    case refused
    /// The session, the room or the sign-in is gone.
    case over

    init(_ error: any Error) {
        self =
            switch error {
            case TimelineLoadError.rateLimited(let seconds): .outage(retryAfter: seconds)
            case TimelineLoadError.unreachable, TimelineLoadError.invalidAnswer: .outage(retryAfter: nil)
            case TimelineLoadError.problem(_, let status) where status >= 500: .outage(retryAfter: nil)
            case TimelineLoadError.notFound, TimelineLoadError.problem(_, 401), TimelineLoadError.problem(_, 403): .over
            default: .refused
            }
    }
}

import Foundation

/// What the device is notified of, in the groups that can be turned off one by one. iOS has no channels for them, so
/// the subscription leaves out what is off (shared/fixtures/web-push/alerts.json).
public enum PushTopic: String, CaseIterable, Sendable {
    case mentions, reactions, follows, posts, events, voice, notices

    /// The types that a server before 0.4.1, which takes 32 at most, is not asked for.
    public static let later: [NotificationKind] = [
        .relationshipsSevered, .customEmojiRequestDecided, .supporterPaymentFailed, .supporterSubscriptionEnded,
        .supporterPlanRetired, .supporterServiceClosure, .autoDeleteLimit,
    ]

    public var kinds: [NotificationKind] {
        switch self {
        case .mentions: [.mention, .quote]
        case .reactions: [.favourite, .boost, .reaction]
        case .follows: [.follow, .followRequest, .followAccepted, .accountMoved]
        case .posts:
            [
                .status, .pollClosed, .scheduledStatusFailed, .replyRequest, .boostRequest, .quoteRequest,
                .interactionAccepted, .interactionRejected,
            ]
        case .events:
            [
                .eventInvited, .eventScheduleConfirmed, .eventChanged, .eventCanceled, .eventReminder, .eventStarted,
                .eventRoomUnavailable, .eventBoardPosted,
            ]
        case .voice: [.voiceRoomInvited, .voiceRoomStarted]
        case .notices:
            [.moderationNotice, .reportResolved, .appealDecided, .announcement, .serviceClosure] + Self.later
        }
    }
}

/// The topics that are off on this device.
public struct PushTopics: Sendable {
    private let suiteName: String?
    private let key = "MutedPushTopics"

    /// Tests keep theirs in a suite of their own.
    public init(suiteName: String? = nil) { self.suiteName = suiteName }

    private var defaults: UserDefaults { suiteName.flatMap(UserDefaults.init(suiteName:)) ?? .standard }

    public var muted: Set<PushTopic> {
        Set((defaults.stringArray(forKey: key) ?? []).compactMap(PushTopic.init(rawValue:)))
    }

    public func mute(_ topic: PushTopic, _ muted: Bool) {
        var topics = self.muted
        if muted { topics.insert(topic) } else { topics.remove(topic) }
        defaults.set(topics.map(\.rawValue).sorted(), forKey: key)
    }

    /// The notification types to subscribe to.
    public var alerts: [String] {
        let muted = muted
        return PushTopic.allCases.filter { !muted.contains($0) }.flatMap(\.kinds).map(\.rawValue)
    }
}

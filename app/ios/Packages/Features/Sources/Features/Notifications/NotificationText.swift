import Domain
import SwiftUI

extension NotificationItem {
    var symbol: String {
        switch type {
        case .mention: "at"
        case .favourite: "star.fill"
        case .boost, .boostRequest: "arrow.2.squarepath"
        case .follow, .followRequest, .adminSignUp: "person.badge.plus"
        case .followAccepted, .interactionAccepted: "checkmark"
        case .interactionRejected: "xmark"
        case .reaction: "face.smiling"
        case .quote, .quoteRequest: "quote.opening"
        case .replyRequest: "arrowshape.turn.up.left"
        case .pollClosed: "chart.bar"
        case .status: "text.bubble"
        case .scheduledStatusFailed: "exclamationmark.triangle"
        case .autoDeleteLimit: "clock.arrow.circlepath"
        case .announcement: "megaphone"
        case .accountMoved, .adminAccountMoved: "arrow.right"
        case .relationshipsSevered: "person.2.slash"
        case .voiceRoomStarted, .voiceRoomInvited: "headphones"
        case .eventInvited, .eventScheduleConfirmed, .eventChanged, .eventReminder, .eventStarted, .eventBoardPosted:
            "calendar"
        case .eventCanceled, .eventRoomUnavailable: "calendar.badge.exclamationmark"
        case .moderationNotice, .appealDecided, .hookAppealDecided, .adminAppeal, .adminHookAppeal:
            "checkmark.shield"
        case .reportResolved, .adminReport: "flag"
        case .customEmojiRequestDecided, .adminCustomEmojiRequest: "face.dashed"
        case .supporterPaymentFailed, .supporterSubscriptionEnded, .supporterPlanRetired, .supporterServiceClosure:
            "heart"
        case .serviceClosure, .adminServiceClosureDue: "power"
        case .adminWebhookDisabled, .adminHookFailing, .adminDomainListFailing, .adminErrorGroup:
            "exclamationmark.triangle"
        case .unknown: "bell"
        }
    }

    /// Whom the notification names: the display name, or the handle of an account whose name is only emoji.
    var actorName: String {
        let name = account?.displayName.compactMap(\.text).joined().trimmingCharacters(in: .whitespacesAndNewlines)
        if let name, !name.isEmpty { return name }
        return account?.handle ?? String(localized: "Someone")
    }

    func title(additional: Int = 0) -> LocalizedStringKey {
        knownTitle(additional: additional) ?? "New notification"
    }

    /// The sentence of a type this version knows.
    func knownTitle(additional: Int = 0) -> LocalizedStringKey? {
        accountTitle(additional: additional) ?? eventTitle ?? noticeTitle ?? moderatorTitle
    }

    private func accountTitle(additional: Int) -> LocalizedStringKey? {
        let actor = actorName
        return switch type {
        case .mention: "\(actor) mentioned you"
        case .favourite where additional > 0: "\(actor) and \(additional) more favourited your post"
        case .boost where additional > 0: "\(actor) and \(additional) more boosted your post"
        case .favourite: "\(actor) favourited your post"
        case .boost: "\(actor) boosted your post"
        case .follow: "\(actor) followed you"
        case .followRequest: "\(actor) requested to follow you"
        case .followAccepted: "\(actor) accepted your follow request"
        case .replyRequest: "\(actor) wants to reply"
        case .quoteRequest: "\(actor) wants to quote your post"
        case .boostRequest: "\(actor) wants to boost your post"
        case .interactionAccepted: "\(actor) approved your interaction"
        case .interactionRejected: "\(actor) declined your interaction"
        case .accountMoved: "\(actor) moved accounts"
        case .reaction: "\(actor) reacted to your post"
        case .quote: "\(actor) quoted your post"
        case .status: "\(actor) posted"
        case .voiceRoomInvited: "\(actor) invited you to a voice chat"
        case .voiceRoomStarted: "\(actor) started a voice chat"
        default: nil
        }
    }

    private var eventTitle: LocalizedStringKey? {
        switch type {
        case .eventInvited: "\(actorName) invited you to an event"
        case .eventBoardPosted: "\(actorName) posted on an event board"
        case .eventScheduleConfirmed: "The date of an event is set"
        case .eventChanged: "An event has changed"
        case .eventCanceled: "An event was canceled"
        case .eventReminder: "An event starts soon"
        case .eventStarted: "An event has started"
        case .eventRoomUnavailable: "The voice room of an event is not available"
        default: nil
        }
    }

    private var noticeTitle: LocalizedStringKey? {
        switch type {
        case .pollClosed: "Voting has ended"
        case .scheduledStatusFailed: "Scheduled post could not be published"
        case .moderationNotice: "Notice from the moderators"
        case .reportResolved: "Your report was resolved"
        case .relationshipsSevered: "You lost follows to a suspension by the moderators"
        case .appealDecided: "Your appeal was decided"
        case .hookAppealDecided: "Your appeal of a refused post was decided"
        case .customEmojiRequestDecided: "Your custom emoji request was decided"
        case .supporterPaymentFailed: "Your supporter payment failed"
        case .supporterSubscriptionEnded: "Your supporter membership has ended"
        case .supporterPlanRetired: "Your supporter plan is being retired"
        case .supporterServiceClosure: "Your supporter membership ends because the server is closing"
        case .announcement: "Announcement from the server"
        case .autoDeleteLimit: "The server limits how long posts are kept"
        case .serviceClosure:
            switch details.state {
            case "rescheduled": "The server’s closure dates have changed"
            case "withdrawn": "The server’s closure was called off"
            default: "The server is closing"
            }
        default: nil
        }
    }

    private var moderatorTitle: LocalizedStringKey? {
        switch type {
        case .adminReport: "New report to review"
        case .adminSignUp: "\(actorName) is waiting for sign-up approval"
        case .adminAppeal: "New appeal to review"
        case .adminHookAppeal: "New appeal of a refused post to review"
        case .adminWebhookDisabled: "A webhook was turned off"
        case .adminHookFailing: "An external review keeps failing"
        case .adminDomainListFailing: "A subscribed block list could not be updated"
        case .adminCustomEmojiRequest: "New custom emoji request to review"
        case .adminAccountMoved: "A restricted account moved to another account"
        case .adminServiceClosureDue: "The server’s closing date has passed"
        case .adminErrorGroup: "The server recorded a new error"
        default: nil
        }
    }

    /// The server's state, outcome or cause in words, or nil when the title already says it or it is not known.
    var stateLabel: LocalizedStringKey? {
        guard let state = details.state else { return nil }
        return switch type {
        case .scheduledStatusFailed: Self.failureLabel(state)
        case .accountMoved: Self.moveLabel(state)
        case .moderationNotice, .appealDecided, .hookAppealDecided:
            switch state {
            case "pending": "Awaiting Review"
            case "upheld": "Decision Upheld"
            case "overturned": "Decision Overturned"
            default: nil
            }
        case .customEmojiRequestDecided, .adminCustomEmojiRequest:
            switch state {
            case "pending": "Awaiting Review"
            case "approved": "Approved"
            case "rejected": "Rejected"
            case "withdrawn": "Withdrawn"
            case "lapsed": "Expired"
            default: nil
            }
        case .supporterPaymentFailed, .supporterSubscriptionEnded, .supporterPlanRetired, .supporterServiceClosure:
            switch state {
            case "pending": "Membership pending"
            case "active": "Membership active"
            case "canceling": "Membership ends with this period"
            case "past_due": "Payment overdue"
            case "lapsed", "expired", "revoked", "abandoned": "Membership ended"
            default: nil
            }
        default: nil
        }
    }

    private static func failureLabel(_ cause: String) -> LocalizedStringKey? {
        switch cause {
        case "restricted": "Your account may not post right now."
        case "reply_unavailable": "The post it replies to is not available."
        case "quote_unavailable": "The post it quotes is not available."
        case "media_unavailable": "An attached file is missing or could not be processed."
        case "invalid": "The post does not meet the server’s rules for posts, such as the length."
        case "rejected": "The server’s automated review refused the post."
        default: nil
        }
    }

    private static func moveLabel(_ outcome: String) -> LocalizedStringKey? {
        switch outcome {
        case "followed": "You now follow the new account."
        case "requested": "Your follow of the new account awaits approval."
        case "blocking": "You block the new account, so you still follow the old one."
        case "blocked_by": "The new account blocks you, so you still follow the old one."
        case "domain_muted": "You mute the new account’s server, so you still follow the old one."
        default: nil
        }
    }
}

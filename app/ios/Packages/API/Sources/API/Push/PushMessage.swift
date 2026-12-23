import Domain
import Foundation
import GeneratedAPI

/// Only authenticated notification IDs and the relay registration survive into the visible notification.
public struct PushMessage: Sendable {
    public let registration: String
    let body: String?
    let encoding: String?
    let encryption: String?
    let cryptoKey: String?

    public init(userInfo: [AnyHashable: Any]) {
        registration = userInfo["registration"] as? String ?? ""
        body = userInfo["body"] as? String
        encoding = userInfo["encoding"] as? String
        encryption = userInfo["encryption"] as? String
        cryptoKey = userInfo["cryptoKey"] as? String
    }

    public struct Alert: Sendable, Equatable {
        public let id: String
        /// What happened, in one sentence.
        public let sentence: String
        /// What it is about: the text of the post, behind its warning, or the name of the event or room.
        public var excerpt: String?
        /// How many notifications of the account are unread now, when the message says so.
        var unread: Int?
    }

    /// A missing body means that the entire encrypted message didn't fit in APNs.
    /// A malformed or unauthenticated body is never treated as a request to look up another notification.
    public func alert(
        for account: SignedInAccount, registry: PushRegistry, credentials: CredentialStore = CredentialStore()
    ) async throws -> Alert? {
        guard let entry = try registry.registration(for: account), entry.relay.id == registration else { return nil }
        if let body {
            let payload = try JSONDecoder().decode(WebPushPayload.self, from: decrypt(body, with: entry.keys))
            let title = payload.title.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty else { return nil }
            return Alert(id: payload.notificationID, sentence: title, unread: payload.unreadCount)
        }
        guard let client = try Self.client(for: account, credentials: credentials) else { return nil }
        let types = (entry.alerts ?? []).compactMap(Components.Schemas.NotificationType.init(rawValue:))
        let page = try await client.generated.listNotifications(
            query: .init(types: types.isEmpty ? nil : types, limit: 1))
        guard case .ok(let response) = page, let value = try response.body.json.value2.items.first, !value.read
        else { return nil }
        return Self.alert(for: ServerNotification(value))
    }

    /// What this message says was read on another device, or nil when it says something else.
    public func readElsewhere(for account: SignedInAccount, registry: PushRegistry) -> ReadElsewhere? {
        guard let body, let entry = try? registry.registration(for: account), entry.relay.id == registration,
            let data = try? decrypt(body, with: entry.keys)
        else { return nil }
        return try? JSONDecoder().decode(ReadElsewhere.self, from: data)
    }

    private func decrypt(_ body: String, with keys: WebPushKeys) throws -> Data {
        guard let encoding else { throw PushFormat.invalid }
        return try keys.decrypt(body: body, encoding: encoding, encryption: encryption, cryptoKey: cryptoKey)
    }

    /// `alert` with what it is about, read from the server while the token is valid.
    public func detailed(
        _ alert: Alert, for account: SignedInAccount, credentials: CredentialStore = CredentialStore()
    ) async throws -> Alert {
        guard alert.excerpt == nil, let client = try Self.client(for: account, credentials: credentials) else {
            return alert
        }
        var result = alert
        result.excerpt = Self.excerpt(of: try await client.notification(alert.id))
        return result
    }

    /// The number for the app icon once this message has arrived, or nil when it is unknown: the unread notifications of
    /// `accounts` together. When the message does not count those of `account`, the server is asked while the token is
    /// valid; later, `alert` is one more.
    public func unread(
        with alert: Alert, for account: SignedInAccount, among accounts: [SignedInAccount],
        counts: UnreadCounts = UnreadCounts(), credentials: CredentialStore = CredentialStore()
    ) async -> Int? {
        let client = try? Self.client(for: account, credentials: credentials)
        return await Self.unread(with: alert, for: account, among: accounts, counts: counts, client: client)
    }

    static func unread(
        with alert: Alert, for account: SignedInAccount, among accounts: [SignedInAccount], counts: UnreadCounts,
        client: APIClient?
    ) async -> Int? {
        do {
            if let unread = alert.unread {
                try counts.save(unread, of: account)
            } else if let marker = try? await client?.notificationMarker() {
                try counts.save(marker.unreadCount, of: account)
            } else {
                try counts.add(alert.id, of: account)
            }
        } catch {
            return nil
        }
        return counts.total(of: accounts)
    }

    /// The extension never refreshes a token (ADR-0007 §4), so an expired one reads nothing.
    private static func client(for account: SignedInAccount, credentials: CredentialStore) throws -> APIClient? {
        guard let credential = try credentials.credential(of: account.id), credential.tokens.expiresAt > .now
        else { return nil }
        return APIClient(origin: account.origin, tokens: FixedAccessToken(credential.tokens.accessToken))
    }

    static func alert(for item: ServerNotification) -> Alert? {
        guard let sentence = sentence(for: item) else { return nil }
        return Alert(id: item.id, sentence: sentence, excerpt: excerpt(of: item))
    }

    static func excerpt(of item: ServerNotification) -> String? {
        let text: String
        if let post = item.status?.items.first?.post {
            text = post.displayedWarning?.plainText ?? post.content.plainText
        } else if item.eventID != nil || item.voiceRoomID != nil {
            text = item.details.subject ?? ""
        } else {
            return nil
        }
        let line = text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !line.isEmpty else { return nil }
        return line.count > 200 ? line.prefix(199) + "…" : line
    }

    /// The server words the message in its body. Without one, the app does, for each type it subscribes to.
    private static func sentence(for item: ServerNotification) -> String? {
        let kind = NotificationKind(name: item.kind)
        if let notice = notice(kind, state: item.details.state) { return notice }
        guard let sender = item.account?.displayName.plainText, !sender.isEmpty else { return nil }
        return switch kind {
        case .mention: String(localized: "\(sender) mentioned you")
        case .quote: String(localized: "\(sender) quoted your post")
        case .favourite: String(localized: "\(sender) favourited your post")
        case .boost: String(localized: "\(sender) boosted your post")
        case .reaction: String(localized: "\(sender) reacted to your post")
        case .follow: String(localized: "\(sender) followed you")
        case .followRequest: String(localized: "\(sender) requested to follow you")
        case .followAccepted: String(localized: "\(sender) accepted your follow request")
        case .accountMoved: String(localized: "\(sender) moved accounts")
        case .status: String(localized: "\(sender) posted")
        case .replyRequest: String(localized: "\(sender) wants to reply")
        case .boostRequest: String(localized: "\(sender) wants to boost your post")
        case .quoteRequest: String(localized: "\(sender) wants to quote your post")
        case .interactionAccepted: String(localized: "\(sender) approved your interaction")
        case .interactionRejected: String(localized: "\(sender) declined your interaction")
        case .eventInvited: String(localized: "\(sender) invited you to an event")
        case .eventBoardPosted: String(localized: "\(sender) posted on an event board")
        case .voiceRoomInvited: String(localized: "\(sender) invited you to a voice chat")
        case .voiceRoomStarted: String(localized: "\(sender) started a voice chat")
        default: nil
        }
    }

    /// The types that name nobody.
    private static func notice(_ kind: NotificationKind, state: String?) -> String? {
        switch kind {
        case .pollClosed: String(localized: "Voting has ended")
        case .scheduledStatusFailed: String(localized: "Scheduled post could not be published")
        case .eventScheduleConfirmed: String(localized: "The date of an event is set")
        case .eventChanged: String(localized: "An event has changed")
        case .eventCanceled: String(localized: "An event was canceled")
        case .eventReminder: String(localized: "An event starts soon")
        case .eventStarted: String(localized: "An event has started")
        case .eventRoomUnavailable: String(localized: "The voice room of an event is not available")
        case .moderationNotice: String(localized: "Notice from the moderators")
        case .reportResolved: String(localized: "Your report was resolved")
        case .appealDecided: String(localized: "Your appeal was decided")
        case .announcement: String(localized: "Announcement from the server")
        case .relationshipsSevered: String(localized: "You lost follows to a suspension by the moderators")
        case .customEmojiRequestDecided: String(localized: "Your custom emoji request was decided")
        case .supporterPaymentFailed: String(localized: "Your supporter payment failed")
        case .supporterSubscriptionEnded: String(localized: "Your supporter membership has ended")
        case .supporterPlanRetired: String(localized: "Your supporter plan is being retired")
        case .supporterServiceClosure:
            String(localized: "Your supporter membership ends because the server is closing")
        case .autoDeleteLimit: String(localized: "The server limits how long posts are kept")
        case .serviceClosure:
            switch state {
            case "rescheduled": String(localized: "The server’s closure dates have changed")
            case "withdrawn": String(localized: "The server’s closure was called off")
            default: String(localized: "The server is closing")
            }
        default: nil
        }
    }
}

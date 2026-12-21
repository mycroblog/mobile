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

    public struct Alert: Sendable {
        public let id: String
        public let body: String
    }

    /// A missing body means that the entire encrypted message didn't fit in APNs.
    /// A malformed or unauthenticated body is never treated as a request to look up another notification.
    public func alert(
        for account: SignedInAccount, registry: PushRegistry, credentials: CredentialStore = CredentialStore()
    ) async throws -> Alert? {
        guard let entry = try registry.registration(for: account), entry.relay.id == registration,
            let credential = try credentials.credential(of: account.id)
        else { return nil }
        if let body {
            guard let encoding else { return nil }
            let data = try entry.keys.decrypt(
                body: body, encoding: encoding, encryption: encryption, cryptoKey: cryptoKey)
            let payload = try JSONDecoder().decode(WebPushPayload.self, from: data)
            let title = payload.title.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty else { return nil }
            return Alert(id: payload.notificationID, body: title)
        }
        guard credential.tokens.expiresAt > .now else { return nil }
        let client = APIClient(origin: account.origin, tokens: FixedAccessToken(credential.tokens.accessToken))
        let page = try await client.generated.listNotifications(query: .init(types: PushSubscription.alerts, limit: 1))
        guard case .ok(let response) = page, let value = try response.body.json.value2.items.first, !value.read
        else { return nil }
        return Self.alert(for: ServerNotification(value))
    }

    static func alert(for item: ServerNotification) -> Alert? {
        guard let sender = item.account?.displayName.plainText, !sender.isEmpty else { return nil }
        let body: String
        switch item.kind {
        case "mention": body = String(localized: "\(sender) mentioned you")
        case "favourite": body = String(localized: "\(sender) favourited your post")
        case "boost": body = String(localized: "\(sender) boosted your post")
        case "follow": body = String(localized: "\(sender) followed you")
        default: return nil
        }
        return Alert(id: item.id, body: body)
    }
}

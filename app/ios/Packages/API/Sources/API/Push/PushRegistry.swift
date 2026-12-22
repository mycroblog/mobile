import Domain
import Foundation

/// All secret material for one subscription. The APNs token is only held in memory.
public struct PushRegistration: Codable, Sendable {
    public let relay: RelayRegistration
    public let keys: WebPushKeys
    public let vapidKey: String
    /// The notification types the server was asked for, or nil when it was not asked yet.
    public let alerts: [String]?

    public init(relay: RelayRegistration, keys: WebPushKeys, vapidKey: String, alerts: [String]? = nil) {
        self.relay = relay
        self.keys = keys
        self.vapidKey = vapidKey
        self.alerts = alerts
    }
}

/// A small App Group index maps accounts to opaque registration IDs. The app is its sole writer.
/// The extension resolves the registration against the current account directory before looking up any key.
public struct PushRegistry: Sendable {
    private let url: URL
    private let items: CredentialStore
    private let removals: CredentialStore

    public init(
        url: URL = SharedContainer.directory().appending(path: "Accounts/push.json"),
        items: CredentialStore = CredentialStore(service: "dev.mycroblog.app.push")
    ) {
        self.url = url
        self.items = items
        removals = CredentialStore(service: items.service + ".deleted", accessGroup: items.accessGroup)
    }

    private func index() throws -> [String: String] {
        do {
            return try JSONDecoder().decode([String: String].self, from: Data(contentsOf: url))
        } catch CocoaError.fileReadNoSuchFile {
            return [:]
        }
    }

    private func write(_ index: [String: String]) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(index).write(
            to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    public func account(for registration: String, among accounts: [SignedInAccount]) -> SignedInAccount? {
        guard !registration.isEmpty, let ids = try? index() else { return nil }
        return accounts.first { !$0.needsSignIn && ids[$0.id] == registration }
    }

    public func registration(for account: SignedInAccount) throws -> PushRegistration? {
        guard let id = try index()[account.id], let item = try items.item(id) else { return nil }
        let registration = try JSONDecoder().decode(PushRegistration.self, from: item)
        guard registration.relay.id == id else { throw CocoaError(.fileReadCorruptFile) }
        return registration
    }

    public func save(_ entry: PushRegistration, for account: SignedInAccount) throws {
        var ids = try index()
        let id = entry.relay.id
        try items.saveItem(JSONEncoder().encode(entry), as: id)
        guard ids[account.id] != id else { return }
        ids[account.id] = id
        do {
            try write(ids)
        } catch {
            try? items.delete(id)
            throw error
        }
    }

    /// Preserve only the relay credential needed to retry an offline deletion.
    public func retire(_ account: SignedInAccount) throws -> String? {
        var ids = try index()
        guard let id = ids.removeValue(forKey: account.id) else { return nil }
        if let entry = try registration(for: account) { try queueRemoval(entry.relay) }
        try items.delete(id)
        try write(ids)
        return id
    }

    public func queueRemoval(_ registration: RelayRegistration) throws {
        try removals.saveItem(JSONEncoder().encode(registration), as: registration.id)
    }

    public func removePending(using relay: PushRelay) async {
        for id in (try? removals.keys()) ?? [] {
            guard let item = try? removals.item(id),
                let registration = try? JSONDecoder().decode(RelayRegistration.self, from: item)
            else { continue }
            do {
                try await relay.remove(registration)
                try removals.delete(id)
            } catch { continue }
        }
    }
}

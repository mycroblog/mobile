import API
import Domain
import Foundation
import UserNotifications

/// One writer for the app's push registrations. The APNs token is requested at launch and never saved.
public actor PushSubscriptions {
    private let accounts: AccountManager
    private let registry: PushRegistry
    private let relay: PushRelay
    private let topics: PushTopics
    private var token: String?
    private var enabled = false
    private var worker: Task<Void, Never>?
    private var needsCheck = false
    private var needsServerCheck = false

    public init(
        accounts: AccountManager, registry: PushRegistry = PushRegistry(), relay: PushRelay = PushRelay(),
        topics: PushTopics = PushTopics()
    ) {
        self.accounts = accounts
        self.registry = registry
        self.relay = relay
        self.topics = topics
        accounts.attach(self)
    }

    public nonisolated func destination(for registration: String) -> ReaderContext? {
        registry.account(for: registration, among: accounts.accounts())?.context
    }

    /// On return from Settings, and whenever the set of signed-in accounts or of chosen topics changes.
    public func refresh(enabled: Bool) async {
        self.enabled = enabled
        await reconcile(checkServer: true)
    }

    public func registered(_ deviceToken: Data) async {
        guard !deviceToken.isEmpty else { return }
        let value = deviceToken.map { String(format: "%02x", $0) }.joined()
        guard value != token else { return }
        let first = token == nil
        token = value
        if enabled { await reconcile(checkServer: first) }
    }

    /// Changes during a request schedule another pass. A token rotation only patches the relay.
    private func reconcile(checkServer: Bool) async {
        needsServerCheck = needsServerCheck || checkServer
        needsCheck = true
        if let worker {
            await worker.value
            return
        }
        // One scene closing must not cancel another scene's pending update.
        let next = Task { await process() }
        worker = next
        await next.value
    }

    private func process() async {
        defer { worker = nil }
        while needsCheck {
            needsCheck = false
            let check = needsServerCheck
            needsServerCheck = false
            for account in accounts.accounts() {
                if needsCheck { break }
                do {
                    if account.needsSignIn {
                        try retire(account)
                    } else if !enabled {
                        if try registry.registration(for: account) != nil {
                            try await accounts.postingClient(for: account).unsubscribe()
                            try retire(account)
                        }
                    } else if let token {
                        try await register(account, token: token, checkServer: check)
                    }
                } catch {
                    // Keep the same endpoint and keys for the next foreground reconciliation.
                    continue
                }
            }
            await registry.removePending(using: relay)
        }
    }

    private func isCurrent(_ account: SignedInAccount, token: String) -> Bool {
        enabled && token == self.token && accounts.accounts().contains { $0.id == account.id && !$0.needsSignIn }
    }

    private func register(_ account: SignedInAccount, token: String, checkServer: Bool) async throws {
        let client = accounts.postingClient(for: account)
        if let entry = try registry.registration(for: account) {
            let valid = try await relay.update(entry.relay, token: token)
            guard isCurrent(account, token: token) else { return }
            if valid {
                guard checkServer else { return }
                let subscription = try await client.pushSubscription()
                guard isCurrent(account, token: token) else { return }
                if subscription?.endpoint == entry.relay.endpoint, subscription?.serverKey == entry.vapidKey,
                    entry.alerts == topics.alerts
                {
                    return
                }
                try await subscribe(entry, for: account, using: client, token: token)
                return
            }
            try retire(account)
        }
        guard let vapidKey = try await client.pushServerKey(), isCurrent(account, token: token) else { return }
        let keys = try WebPushKeys()
        let registration = try await relay.register(token: token, vapidKey: vapidKey)
        let entry = PushRegistration(relay: registration, keys: keys, vapidKey: vapidKey)
        guard isCurrent(account, token: token) else {
            try registry.queueRemoval(registration)
            return
        }
        // Publish the lookup and secrets before the server can send the first push.
        do {
            try registry.save(entry, for: account)
        } catch {
            try registry.queueRemoval(registration)
            throw error
        }
        try await subscribe(entry, for: account, using: client, token: token)
    }

    private func subscribe(
        _ entry: PushRegistration, for account: SignedInAccount, using client: APIClient, token: String
    ) async throws {
        let alerts = topics.alerts
        let subscription = try await client.subscribe(endpoint: entry.relay.endpoint, keys: entry.keys, alerts: alerts)
        guard isCurrent(account, token: token) else { return }
        if subscription.serverKey != entry.vapidKey {
            guard try await relay.update(entry.relay, token: token, vapidKey: subscription.serverKey),
                isCurrent(account, token: token)
            else { return }
        }
        try registry.save(
            PushRegistration(
                relay: entry.relay, keys: entry.keys, vapidKey: subscription.serverKey, alerts: alerts),
            for: account)
    }

    func forget(_ account: SignedInAccount) {
        try? retire(account)
        Task { await registry.removePending(using: relay) }
    }

    private func retire(_ account: SignedInAccount) throws {
        guard let id = try registry.retire(account) else { return }
        UNUserNotificationCenter.current().getDeliveredNotifications { notifications in
            let identifiers = notifications.filter {
                $0.request.content.userInfo["registration"] as? String == id
            }.map { $0.request.identifier }
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: identifiers)
        }
    }
}

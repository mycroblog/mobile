import API
import Domain
import Foundation
import UserNotifications

/// The network and the expiry callback compete to deliver one nonempty alert.
final class NotificationService: UNNotificationServiceExtension {
    private let delivery = Delivery()

    override func didReceive(
        _ request: UNNotificationRequest, withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
    ) {
        let message = PushMessage(userInfo: request.content.userInfo)
        let registry = PushRegistry()
        let directory = AccountDirectory()
        delivery.begin(contentHandler, registration: message.registration, registry: registry, directory: directory)
        let accounts = directory.load()
        guard let account = registry.account(for: message.registration, among: accounts) else {
            delivery.finish()
            return
        }
        Task { [delivery] in
            guard let alert = try? await message.alert(for: account, registry: registry) else {
                delivery.finish()
                return
            }
            // What the message itself says is ready before the server is asked for more.
            delivery.keep(alert)
            let counting = Task {
                if let unread = await message.unread(with: alert, for: account, among: accounts) {
                    delivery.keep(unread: unread)
                }
            }
            // The number is not worth a late alert: past this, the account counts one more than before.
            let limit = Task {
                try await Task.sleep(for: .seconds(4))
                counting.cancel()
            }
            if let detailed = try? await message.detailed(alert, for: account) { delivery.keep(detailed) }
            await counting.value
            limit.cancel()
            delivery.finish()
        }
    }

    override func serviceExtensionTimeWillExpire() {
        delivery.finish()
    }
}

/// The non-Sendable system callback is stored and claimed exactly once, under the lock.
private final class Delivery: @unchecked Sendable {
    private let lock = NSLock()
    private var deliver: ((PushMessage.Alert?, Int?) -> Void)?
    private var best: PushMessage.Alert?
    private var unread: Int?

    func begin(
        _ handler: @escaping (UNNotificationContent) -> Void, registration: String,
        registry: PushRegistry, directory: AccountDirectory
    ) {
        lock.withLock {
            deliver = { alert, unread in
                let content = UNMutableNotificationContent()
                content.title = "mycroblog"
                content.body = String(localized: "New notification")
                content.sound = .default
                content.userInfo = ["registration": registration]
                // Without a number the icon keeps the one it has.
                content.badge = unread.map { NSNumber(value: $0) }
                let accounts = directory.load()
                if let account = registry.account(for: registration, among: accounts) {
                    content.title = account.displayName.isEmpty ? account.address : account.displayName
                    content.threadIdentifier = registration
                    content.targetContentIdentifier = account.id
                    if let alert {
                        if let excerpt = alert.excerpt {
                            content.title = alert.sentence
                            content.body = excerpt
                            if accounts.count > 1 { content.subtitle = account.address }
                        } else {
                            content.body = alert.sentence
                        }
                        content.userInfo["notificationID"] = alert.id
                    }
                }
                handler(content)
            }
        }
    }

    /// The alert to deliver, now that this much of it is known.
    func keep(_ alert: PushMessage.Alert) {
        lock.withLock { best = alert }
    }

    /// The number for the app icon.
    func keep(unread: Int) {
        lock.withLock { self.unread = unread }
    }

    func finish() {
        let (handler, alert, unread) = lock.withLock {
            defer { deliver = nil }
            return (deliver, best, self.unread)
        }
        handler?(alert, unread)
    }
}

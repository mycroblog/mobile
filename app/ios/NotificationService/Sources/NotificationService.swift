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
        guard let account = registry.account(for: message.registration, among: directory.load()) else {
            delivery.finish()
            return
        }
        Task { [delivery] in
            let alert = try? await message.alert(for: account, registry: registry)
            delivery.finish(alert)
        }
    }

    override func serviceExtensionTimeWillExpire() {
        delivery.finish()
    }
}

/// The non-Sendable system callback is stored and claimed exactly once, under the lock.
private final class Delivery: @unchecked Sendable {
    private let lock = NSLock()
    private var deliver: ((PushMessage.Alert?) -> Void)?

    func begin(
        _ handler: @escaping (UNNotificationContent) -> Void, registration: String,
        registry: PushRegistry, directory: AccountDirectory
    ) {
        lock.withLock {
            deliver = { alert in
                let content = UNMutableNotificationContent()
                content.title = "mycroblog"
                content.body = String(localized: "New notification")
                content.userInfo = ["registration": registration]
                if let account = registry.account(for: registration, among: directory.load()) {
                    content.title = account.displayName.isEmpty ? account.address : account.displayName
                    content.threadIdentifier = registration
                    content.targetContentIdentifier = account.id
                    if let alert {
                        content.body = alert.body
                        content.userInfo["notificationID"] = alert.id
                    }
                }
                handler(content)
            }
        }
    }

    func finish(_ alert: PushMessage.Alert? = nil) {
        let handler = lock.withLock {
            defer { deliver = nil }
            return deliver
        }
        handler?(alert)
    }
}

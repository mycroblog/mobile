import Foundation
import UserNotifications

/// Keep the account, server, post and attachment names off the lock screen.
public enum ShareNotice {
    public static func show(_ key: String) async {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        switch settings.authorizationStatus {
        case .notDetermined:
            guard (try? await center.requestAuthorization(options: [.alert, .provisional])) == true else { return }
        case .authorized, .provisional, .ephemeral: break
        default: return
        }
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Shared post not sent")
        content.body = String(localized: "Open mycroblog to review the unsent post.")
        let request = UNNotificationRequest(identifier: ShareInbox.prefix + key, content: content, trigger: nil)
        try? await center.add(request)
    }

    public static func clear(_ keys: [String]) {
        guard !keys.isEmpty else { return }
        let ids = keys.map { ShareInbox.prefix + $0 }
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: ids)
        center.removeDeliveredNotifications(withIdentifiers: ids)
    }
}

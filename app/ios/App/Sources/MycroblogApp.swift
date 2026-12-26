import AppData
import Domain
import Features
import SwiftUI
import UIKit
import UserNotifications

/// The app's one place of assembly (ADR-0009 §6).
@main
struct MycroblogApp: App {
    @UIApplicationDelegateAdaptor(TransferDelegate.self) private var delegate
    @Environment(\.scenePhase) private var scenePhase
    private let session: ReaderSession
    private let badge: UnreadBadge
    private let launch: Task<Void, Never>

    init() {
        #if DEBUG
            RecordedMy.start()
            let lookup = RecordedMy.isPlaying ? RemoteInstanceLookup(session: .shared) : RemoteInstanceLookup()
        #else
            let lookup = RemoteInstanceLookup()
        #endif
        let sync = (try? TimelineStore.app()).map { TimelineSync(store: $0, source: RemoteTimelineSource()) }
        let accounts = AccountManager(backgroundTime: Self.backgroundTask, sync: sync)
        let outbox = try? PostingQueue.app(accounts: accounts)
        let session = ReaderSession(
            instanceLookup: lookup, sync: sync, serverStore: ChosenServerStore(),
            accountManager: accounts, outbox: outbox)
        session.postingUnavailable = outbox == nil
        session.makeVoiceMedia = { VoiceMediaEngine() }
        let badge = UnreadBadge(accounts: accounts) { [weak session] count, each in
            await session?.countedUnread(each)
            try? await UNUserNotificationCenter.current().setBadgeCount(count)
        }
        session.showUnread = { counts in Task { await badge.update(counts) } }
        self.badge = badge
        self.session = session
        launch = Task {
            #if DEBUG
                await TestSeam.apply(to: session, accounts: accounts, outbox: outbox)
            #endif
            outbox?.start()
            await accounts.resumeSocialActions()
            await session.prune()
            session.prepareEmoji()
            await session.refreshIfStale()
        }
        delegate.outbox = outbox
        delegate.badge = badge
        delegate.session = session
        #if !BETA_WITHOUT_PUSH
            let subscriptions = PushSubscriptions(accounts: accounts)
            delegate.subscriptions = subscriptions
            session.showRead = { read, context in Task { await subscriptions.remove(read, in: context) } }
        #endif
    }

    var body: some Scene {
        WindowGroup(for: ReaderContext.self) { $context in
            RootView(session: session, windowContext: $context)
                .task(id: scenePhase == .active ? session.accounts : nil) {
                    guard scenePhase == .active else { return }
                    async let counting: Void = badge.refresh()
                    await delegate.checkAuthorization()
                    await counting
                }
                .task(id: scenePhase) {
                    guard scenePhase == .active else { return }
                    refresh()
                    await delegate.outbox?.resumeShares()
                }
                #if DEBUG
                    .modifier(RecordedMy.Curtain(launch: launch))
                #endif
        }
    }

    /// The accounts may have changed elsewhere while the app was away. A scene that leaves does not end the reading.
    private func refresh() {
        Task {
            await launch.value
            await session.refreshIfStale()
        }
    }

    /// The app's background task, which keeps it from being suspended in the middle of a token refresh
    /// (ADR-0007 §4). Its expiry ends it, as UIKit requires.
    private static let backgroundTask = BackgroundTime { name, expired in
        await MainActor.run {
            let task = BackgroundTask()
            task.identifier = UIApplication.shared.beginBackgroundTask(withName: name) {
                expired()
                task.end()
            }
            return { Task { @MainActor in task.end() } }
        }
    }
}

/// A background task of the app, ended once, whether its work or its expiry ends it first.
@MainActor
private final class BackgroundTask {
    var identifier = UIBackgroundTaskIdentifier.invalid

    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}

/// SwiftUI owns the delegate for the lifetime of the app, including a launch to finish a transfer.
private final class TransferDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    var outbox: PostingQueue?
    var subscriptions: PushSubscriptions?
    var badge: UnreadBadge?
    weak var session: ReaderSession?
    private var lastResponse: String?
    private var requestedToken = false

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    func application(
        _ application: UIApplication, configurationForConnecting scene: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        if let response = options.notificationResponse, let tap = NotificationTap(response) { open(tap) }
        // SwiftUI wraps the supplied delegate. Reusing its scene configuration forwards back into itself.
        return UISceneConfiguration(name: nil, sessionRole: scene.role)
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping @Sendable () -> Void
    ) {
        let tap = NotificationTap(response)
        Task { @MainActor in
            if let tap { open(tap) }
            completionHandler()
        }
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping @Sendable (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .list, .sound])
        Task { @MainActor in await badge?.arrived() }
    }

    private func open(_ tap: NotificationTap) {
        guard tap.request != lastResponse, let context = subscriptions?.destination(for: tap.registration)
        else { return }
        lastResponse = tap.request
        session?.openNotification(in: context, id: tap.id)
    }

    private static let options: UNAuthorizationOptions = [.alert, .sound, .badge]

    /// The user's decision. A permission from before the app asked for sounds covers alerts alone, and asking again
    /// shows no prompt.
    @concurrent private static func authorizationStatus() async -> UNAuthorizationStatus {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        if settings.authorizationStatus == .authorized, settings.soundSetting == .notSupported {
            _ = try? await center.requestAuthorization(options: options)
        }
        return settings.authorizationStatus
    }

    func checkAuthorization() async {
        #if DEBUG
            guard UserDefaults.standard.string(forKey: TestSeam.argument) == nil else { return }
        #endif
        guard let session, subscriptions != nil else { return }
        session.pushTopicsChanged = { [weak self] in Task { await self?.checkAuthorization() } }
        let status = await Self.authorizationStatus()
        guard !Task.isCancelled else { return }
        session.pushPermission =
            switch status {
            case .authorized: .allowed
            case .denied: .denied
            default: .notAsked
            }
        if status == .notDetermined || status == .provisional {
            session.requestPush = { [weak self] in
                self?.session?.requestPush = nil
                Task {
                    _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: Self.options)
                    await self?.checkAuthorization()
                }
            }
        } else {
            session.requestPush = nil
        }
        let enabled = status == .authorized
        if enabled, !session.accounts.isEmpty, !requestedToken {
            requestedToken = true
            UIApplication.shared.registerForRemoteNotifications()
        }
        if !enabled { requestedToken = false }
        await subscriptions?.refresh(enabled: enabled)
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        Task { await subscriptions?.registered(token) }
    }

    /// Only a message that shows nothing comes here, also while the app is in the background.
    func application(
        _ application: UIApplication, didReceiveRemoteNotification userInfo: [AnyHashable: Any],
        fetchCompletionHandler completionHandler: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        let message = QuietPush(userInfo: userInfo)
        Task {
            let read = await subscriptions?.receive(message)
            if let read { await badge?.receive(read.unread, of: read.account) }
            completionHandler(read == nil ? .noData : .newData)
        }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: any Error) {
        requestedToken = false
    }

    func application(
        _ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        guard let outbox else {
            completionHandler()
            return
        }
        outbox.handleEvents(identifier: identifier, completion: completionHandler)
    }
}

/// Copy only the typed route values before leaving the system callback's isolation domain.
private nonisolated struct NotificationTap: Sendable {
    let request: String
    let registration: String
    let id: String?

    init?(_ response: UNNotificationResponse) {
        let notification = response.notification
        let userInfo = notification.request.content.userInfo
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier,
            let registration = userInfo["registration"] as? String, !registration.isEmpty
        else { return nil }
        request = notification.request.identifier
        self.registration = registration
        id = userInfo["notificationID"] as? String
    }
}

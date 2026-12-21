import AppData
import Features
import SwiftUI
import UIKit

/// The app's one place of assembly (ADR-0009 §6).
@main
struct MycroblogApp: App {
    @UIApplicationDelegateAdaptor(TransferDelegate.self) private var delegate
    @Environment(\.scenePhase) private var scenePhase
    private let session: ReaderSession

    init() {
        // The store is a cache of what the servers hold (ADR-0008 §1); without it, no timeline is read.
        let sync = (try? TimelineStore.app()).map { TimelineSync(store: $0, source: RemoteTimelineSource()) }
        let accounts = AccountManager(backgroundTime: Self.backgroundTask, sync: sync)
        let outbox = try? PostingQueue.app(accounts: accounts)
        session = ReaderSession(
            instanceLookup: RemoteInstanceLookup(), sync: sync, serverStore: ChosenServerStore(),
            accountManager: accounts, outbox: outbox)
        delegate.outbox = outbox
        Task { [session] in
            #if DEBUG
                await TestSeam.apply(to: session, accounts: accounts, outbox: outbox)
            #endif
            outbox?.start()
            await session.prune()
            await session.refreshAccounts()
        }
    }

    var body: some Scene {
        WindowGroup {
            RootView(session: session)
                .task(id: scenePhase) {
                    guard scenePhase == .active else { return }
                    await delegate.outbox?.resumeShares()
                }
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
private final class TransferDelegate: NSObject, UIApplicationDelegate {
    var outbox: PostingQueue?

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

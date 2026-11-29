import AppData
import Features
import SwiftUI
import UIKit

/// The app's one place of assembly (ADR-0009 §6).
@main
struct MycroblogApp: App {
    private let session: ReaderSession

    init() {
        // The store is a cache of what the servers hold (ADR-0008 §1); without it, no timeline is read.
        let sync = (try? TimelineStore.app()).map { TimelineSync(store: $0, source: RemoteTimelineSource()) }
        let accounts = AccountManager(backgroundTime: Self.backgroundTask, sync: sync)
        session = ReaderSession(
            instanceLookup: RemoteInstanceLookup(), sync: sync, serverStore: ChosenServerStore(),
            accountManager: accounts)
        Task { [session] in
            #if DEBUG
                await TestSeam.apply(to: session, accounts: accounts)
            #endif
            await session.prune()
            await session.refreshAccounts()
        }
    }

    var body: some Scene {
        WindowGroup {
            RootView(session: session)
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

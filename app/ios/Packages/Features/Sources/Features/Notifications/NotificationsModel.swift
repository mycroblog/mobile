import Domain
import Foundation
import Observation

/// The list and badge both come from the store. The server counts unread items beyond the loaded pages.
@Observable
final class NotificationsModel {
    let context: ReaderContext
    private(set) var snapshot = NotificationSnapshot.empty
    private(set) var hasReadStore = false
    private(set) var status: TimelineModel.Status = .idle
    private(set) var failedReads: Set<String> = []
    @ObservationIgnored private let sync: any ReaderSync
    @ObservationIgnored private var failedLoadingOlder = false
    @ObservationIgnored private var reading: Set<String> = []

    init(context: ReaderContext, sync: any ReaderSync) {
        self.context = context
        self.sync = sync
    }

    /// The active scene observes the badge even while the user is reading another tab.
    func observe() async {
        do {
            for try await value in sync.store.observeNotifications(in: context) {
                guard !Task.isCancelled else { return }
                snapshot = value
                failedReads.formIntersection(value.items.filter { !$0.isRead }.map(\.id))
                let needsInitialPage = !hasReadStore && !value.wasLoaded
                hasReadStore = true
                if needsInitialPage { await refresh() }
            }
        } catch {
            if !Task.isCancelled {
                hasReadStore = true
                status = .failed(.unreachable, retryAt: nil)
            }
        }
    }

    func refresh() async { await load(older: false) }

    func loadOlder() async {
        guard snapshot.hasOlder else { return }
        await load(older: true)
    }

    func retry() async {
        if failedLoadingOlder, snapshot.hasOlder { await loadOlder() } else { await refresh() }
    }

    private func load(older: Bool) async {
        guard status != .loadingOlder, status != .refreshing else { return }
        if case .failed(_, let date?) = status, date > .now { return }
        status = older ? .loadingOlder : .refreshing
        do {
            if older {
                try await sync.loadOlderNotifications(in: context)
            } else {
                try await sync.refreshNotifications(in: context)
            }
            status = .idle
        } catch is CancellationError {
            status = .idle
        } catch {
            failedLoadingOlder = older
            let failure = error as? TimelineLoadError ?? .invalidAnswer
            var retryAt: Date?
            if case .rateLimited(let seconds?) = failure {
                retryAt = Date.now.addingTimeInterval(TimeInterval(seconds))
            }
            status = .failed(failure, retryAt: retryAt)
        }
    }

    private var resolved: NotificationItem?

    func item(_ id: String) -> NotificationItem? {
        snapshot.items.first { $0.id == id } ?? (resolved?.id == id ? resolved : nil)
    }

    func resolve(_ id: String) async -> NotificationItem? {
        guard let item = try? await sync.resolveNotification(id, in: context), !Task.isCancelled else { return nil }
        resolved = item
        return item
    }

    func markThrough(_ id: String) async throws {
        try await sync.markNotifications(through: id, in: context)
    }

    func dismiss(_ id: String) async throws {
        try await sync.dismissNotification(id, in: context)
        if resolved?.id == id { resolved = nil }
        failedReads.remove(id)
    }

    /// Only a tap marks an item. Restoring a selection or displaying the list never changes read state.
    func markRead(_ item: NotificationItem) async {
        guard !item.isRead, reading.insert(item.id).inserted else { return }
        defer { reading.remove(item.id) }
        failedReads.remove(item.id)
        do {
            try await sync.readNotification(item.id, in: context)
        } catch {
            if !Task.isCancelled { failedReads.insert(item.id) }
        }
    }
}

extension NotificationItem {
    /// The warning replaces the body, including for VoiceOver.
    var excerpt: String? {
        guard let post = status?.post else { return nil }
        let text = post.displayedWarning?.plainText ?? post.article?.title ?? post.content.plainText
        return text.isEmpty ? nil : text
    }
}

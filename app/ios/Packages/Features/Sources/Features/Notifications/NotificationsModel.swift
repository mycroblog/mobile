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

/// Fold only repeated boosts or favourites of the same visible post. Never combine unknown targets.
struct NotificationGroup: Identifiable {
    private struct Key: Hashable {
        let kind: String
        let post: String
    }

    let first: NotificationItem
    private(set) var others: [NotificationItem] = []
    var id: String { first.id }
    var items: [NotificationItem] { [first] + others }
    var summary: NotificationItem {
        var item = first
        item.isRead = first.isRead && others.allSatisfy(\.isRead)
        return item
    }

    static func rows(_ items: [NotificationItem], mentions: Bool) -> [Self] {
        var result = [Self]()
        var indexes = [Key: Int]()
        for item in items {
            if mentions && !["mention", "quote", "status"].contains(item.kind) { continue }
            if ["boost", "favourite"].contains(item.kind), let post = item.status?.post, post.filterLabel == nil {
                let key = Key(kind: item.kind, post: post.id)
                if let index = indexes[key] {
                    result[index].others.append(item)
                    continue
                }
                indexes[key] = result.count
            }
            result.append(Self(first: item))
        }
        return result
    }
}

extension NotificationItem {
    var requestAction: ((Bool) -> CommunityAction)? {
        guard status?.post.filterLabel == nil else { return nil }
        switch kind {
        case "follow_request":
            guard let id = account?.id else { return nil }
            return { .followRequest(id, accept: $0) }
        case "reply_request", "quote_request", "boost_request":
            guard let id = details.interactionID else { return nil }
            return { .request(.interaction(nil), id, accept: $0) }
        default: return nil
        }
    }

    var community: CommunityRoute? {
        switch kind {
        case "report_resolved": .reports
        case "moderation_notice", "appeal_decided", "hook_appeal_decided": .moderation
        case "announcement": .announcements
        case "follow_request": .follows
        case "reply_request", "quote_request", "boost_request": .interactions
        default: nil
        }
    }

    var accountSection: AccountSection? {
        switch kind {
        case "custom_emoji_request_decided": .emojiRequests
        case "supporter_payment_failed", "supporter_subscription_ended", "supporter_plan_retired": .membership
        default: nil
        }
    }
}

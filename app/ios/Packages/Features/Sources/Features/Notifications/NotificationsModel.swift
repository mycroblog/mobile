import Domain
import Foundation
import Observation

/// The list and badge both come from the store. The server counts unread items beyond the loaded pages.
@Observable
final class NotificationsModel {
    let context: ReaderContext
    private(set) var snapshot = NotificationSnapshot.empty
    /// Apart from the snapshot, for what shows the number alone.
    private(set) var unreadCount = 0
    private(set) var hasReadStore = false
    private(set) var status: TimelineModel.Status = .idle
    private(set) var failedReads: Set<String> = []
    @ObservationIgnored private let sync: any ReaderSync
    private var failedLoadingOlder = false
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
                if unreadCount != value.unreadCount { unreadCount = value.unreadCount }
                failedReads.formIntersection(value.items.filter { !$0.isRead }.map(\.id))
                let needsInitialPage = !hasReadStore && !value.wasLoaded
                if !hasReadStore { hasReadStore = true }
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

    var failedToLoadOlder: Bool {
        if case .failed = status { return failedLoadingOlder }
        return false
    }

    var canLoadOlder: Bool {
        switch status {
        case .idle: true
        case .failed: !failedLoadingOlder
        default: false
        }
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

    func dismiss(_ ids: [String]) async throws {
        try await sync.dismissNotifications(ids, in: context)
        if let resolved, ids.contains(resolved.id) { self.resolved = nil }
        failedReads.subtract(ids)
    }

    /// Only a tap marks an item. Restoring a selection or displaying the list never changes read state.
    func markRead(_ item: NotificationItem) async { await markRead([item]) }

    func markRead(_ items: [NotificationItem]) async {
        let ids = items.filter { !$0.isRead && reading.insert($0.id).inserted }.map(\.id)
        guard !ids.isEmpty else { return }
        defer { reading.subtract(ids) }
        failedReads.subtract(ids)
        do {
            let failed = try await sync.readNotifications(ids, in: context)
            if !Task.isCancelled { failedReads.formUnion(failed) }
        } catch {
            if !Task.isCancelled { failedReads.formUnion(ids) }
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

/// Fold only repeated boosts or favourites of the same visible post. Never combine unknown targets. A group is named by
/// the post and what was done with it: another member leaves it the same group.
struct NotificationGroup: Identifiable {
    private struct Key: Hashable {
        let kind: String
        let post: String
    }

    let id: String
    let first: NotificationItem
    private(set) var others: [NotificationItem] = []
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
                result.append(Self(id: "\(key.kind) \(key.post)", first: item))
                continue
            }
            result.append(Self(id: item.id, first: item))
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
        case "announcement": details.announcementID.map(CommunityRoute.announcement) ?? .announcements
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

    /// A notice names an account without being about its profile.
    var isAccountNotice: Bool { [.accountMoved, .adminAccountMoved, .relationshipsSevered].contains(type) }

    /// The account whose profile the notification opens, when it has nothing else to show.
    var profileID: String? {
        guard status == nil, eventID == nil, voiceRoomID == nil, accountSection == nil, community == nil,
            !isAccountNotice
        else { return nil }
        return account?.id
    }
}

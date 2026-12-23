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
    /// What the server did not take as read. It is not asked again before the list was read or looked at anew.
    private(set) var refused: Set<String> = []
    /// The tap on an alert whose notification is about to open over the list. The reader has not come for the list.
    var openingAlert: UUID?
    /// Told what the store holds as read, each time that changes.
    @ObservationIgnored private let onRead: (Set<String>) -> Void
    @ObservationIgnored private var read: Set<String> = []
    @ObservationIgnored private let sync: any ReaderSync
    private var failedLoadingOlder = false
    @ObservationIgnored private var reading: Set<String> = []
    /// The notification through which all were read last.
    @ObservationIgnored private var through: String?

    init(context: ReaderContext, sync: any ReaderSync, onRead: @escaping (Set<String>) -> Void = { _ in }) {
        self.context = context
        self.onRead = onRead
        self.sync = sync
    }

    /// The active scene observes the badge even while the user is reading another tab.
    func observe() async {
        do {
            for try await value in sync.store.observeNotifications(in: context) {
                guard !Task.isCancelled else { return }
                snapshot = value
                if unreadCount != value.unreadCount { unreadCount = value.unreadCount }
                let read = Set(value.items.filter(\.isRead).map(\.id))
                if self.read != read {
                    self.read = read
                    onRead(read)
                }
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
            refused = []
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

    /// Reads what the list shows while the reader looks at it: everything up to the newest notification, also what is
    /// not loaded, or each of the mentions listed. `anew` when the reader has just come to it.
    func readListed(mentions: Bool, anew: Bool) {
        if anew {
            refused = []
            through = nil
        }
        let unread = snapshot.items.filter { !$0.isRead }
        if mentions {
            let listed = unread.filter { $0.isMention && !refused.contains($0.id) }
            if !listed.isEmpty { Task { await markRead(listed) } }
        } else if let newest = snapshot.items.first?.id, snapshot.unreadCount > 0 || !unread.isEmpty,
            newest != through, !refused.contains(newest)
        {
            through = newest
            Task {
                do {
                    try await sync.markNotifications(through: newest, in: context)
                } catch {
                    if through == newest { through = nil }
                    refused.insert(newest)
                }
            }
        }
    }

    func dismiss(_ ids: [String]) async throws {
        try await sync.dismissNotifications(ids, in: context)
        if let resolved, ids.contains(resolved.id) { self.resolved = nil }
    }

    func markRead(_ item: NotificationItem) async { await markRead([item]) }

    func markRead(_ items: [NotificationItem]) async {
        let ids = items.filter { !$0.isRead && reading.insert($0.id).inserted }.map(\.id)
        guard !ids.isEmpty else { return }
        defer { reading.subtract(ids) }
        do {
            let failed = try await sync.readNotifications(ids, in: context)
            if !Task.isCancelled { refused.formUnion(failed) }
        } catch {
            if !Task.isCancelled { refused.formUnion(ids) }
        }
    }
}

/// One stay of the reader at the list, from coming to it until another screen is shown. What was unread meanwhile keeps
/// its mark, although the list has read it.
struct NotificationVisit {
    /// What of the list decides whether and what it reads.
    struct Look: Equatable {
        /// Whether the list is the screen shown, also while the app is in the background.
        var isShown: Bool
        var isOnScreen: Bool
        var mentions: Bool
        var unread: [String]
        var newest: String?
        var unreadCount: Int
        var refused: Set<String>
    }

    private(set) var marked: Set<String> = []
    private var isStaying = false
    private var isLooking = false

    /// Whether the list is to read what it shows, and whether the reader has just come to it.
    mutating func see(_ look: Look) -> (reads: Bool, anew: Bool) {
        if look.isShown, !isStaying { marked = [] }
        isStaying = look.isShown
        let looks = look.isShown && look.isOnScreen
        let anew = looks && !isLooking
        isLooking = looks
        if looks, !marked.isSuperset(of: look.unread) { marked.formUnion(look.unread) }
        return (looks, anew)
    }

    /// The list is out of sight, so that its marks do not go away before the eyes of the reader.
    mutating func leave() { self = Self() }

    func shown(_ items: [NotificationItem]) -> [NotificationItem] {
        guard !marked.isEmpty else { return items }
        return items.map { item in
            guard item.isRead, marked.contains(item.id) else { return item }
            var item = item
            item.isRead = false
            return item
        }
    }
}

extension NotificationItem {
    /// Whether it speaks to the reader.
    var isMention: Bool { ["mention", "quote", "status"].contains(kind) }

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
            if mentions && !item.isMention { continue }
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
        case "supporter_payment_failed", "supporter_subscription_ended", "supporter_plan_retired":
            ServerFinances.areShown ? .membership : nil
        default: nil
        }
    }

    /// A notice names an account without being about its profile.
    var isAccountNotice: Bool {
        [
            .accountMoved, .adminAccountMoved, .relationshipsSevered, .supporterPaymentFailed,
            .supporterSubscriptionEnded, .supporterPlanRetired,
        ].contains(type)
    }

    /// The account whose profile the notification opens, when it has nothing else to show.
    var profileID: String? {
        guard status == nil, eventID == nil, voiceRoomID == nil, accountSection == nil, community == nil,
            !isAccountNotice
        else { return nil }
        return account?.id
    }
}

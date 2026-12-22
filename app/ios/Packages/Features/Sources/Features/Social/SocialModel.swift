import Domain
import Foundation
import Observation

/// A reader's open destinations contain IDs only. The same account in another window has its own stack.
/// The screens of one event under its page.
enum EventPart: Codable, Hashable, Sendable {
    case attendees, invitations, dates, board
    /// The votes for one date.
    case ballots(String)
}

enum SocialRoute: Codable, Hashable, Sendable {
    case tab(TopLevelDestination)
    case profile(String)
    case accountSettings
    case followers(String)
    case following(String)
    case hashtag(String)
    case community(CommunityRoute)
    case voice(String)
    case event(String)
    case eventPart(String, EventPart)
    case thread(String)
    case conversation(String)
    /// A notification of the list, by its ID.
    case notification(String)
}

struct SocialPaths: Hashable, Sendable, RawRepresentable {
    private var paths: [String: [String: [SocialRoute]]] = [:]

    init() {}

    init?(rawValue: String) {
        guard let decoded = try? JSONDecoder().decode([String: [String: [SocialRoute]]].self, from: Data(rawValue.utf8))
        else { return nil }
        paths = decoded
    }

    var rawValue: String {
        // Values with a raw value are compared by it, so equal paths need equal text.
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let encoded = try? encoder.encode(paths) else { return "{}" }
        return String(decoding: encoded, as: UTF8.self)
    }

    subscript(_ context: ReaderContext?, _ destination: TopLevelDestination) -> [SocialRoute] {
        get {
            guard let context else { return [] }
            return paths[context.key]?[destination.rawValue] ?? []
        }
        set {
            guard let context, context.isSignedIn else { return }
            paths[context.key, default: [:]][destination.rawValue] = newValue
        }
    }

    mutating func keep(only contexts: [ReaderContext]) {
        let remaining = Set(contexts.map(\.key))
        paths = paths.filter { remaining.contains($0.key) }
    }
}

@Observable
final class SocialModel {
    /// The account as the server last told of it: what it may do can change while the model lives.
    private(set) var account: SignedInAccount
    let client: any SocialService
    private let session: SocialSession
    private(set) var pending: [PendingSocialItem] = []
    /// The queued action of each target apart, so that a row depends only on that of its own post or account.
    @ObservationIgnored private var queued: [String: QueuedAction] = [:]
    /// Why the last retry or discard of a pending action failed, by the action, for every row that shows it.
    private(set) var pendingFailures: [PendingSocialItem.ID: String] = [:]
    private(set) var unreadConversations = 0
    /// What the store knows of the reader's relationships, by account ID.
    private(set) var relationships: [String: Relationship] = [:]
    /// When each relationship was last learned. An answer that was asked for before does not replace it.
    @ObservationIgnored private var relationshipTimes: [String: Date] = [:]
    /// The posts whose content warning the reader opened, and those whose hidden media they showed, on any screen.
    private(set) var openedContentWarnings: Set<String> = []
    private(set) var shownMedia: Set<String> = []
    /// Requests the reader answered here. An ID never returns, so every list hides it at once.
    private(set) var answered = Set<String>()
    private(set) var readAnnouncements = Set<String>()
    /// Grows with every answered request, for screens that count what is left.
    private(set) var answers = 0
    /// How often each feed or collection went out of date. A change names what it touches, so that every other open
    /// list keeps the pages it has loaded. A post action touches none: the store replaces the one post.
    private var feedVersions: [SocialFeed: Int] = [:]
    private var recordVersions: [SocialRecordKind: Int] = [:]
    /// Grows when a block, a mute or a filter changes what any list of posts may show.
    private var audience = 0

    let emoji: EmojiCatalog

    init(account: SignedInAccount, session: SocialSession, emoji: EmojiCatalog = EmojiCatalog()) {
        self.emoji = emoji
        self.account = account
        self.session = session
        client = session.service
    }

    func update(_ account: SignedInAccount) {
        if account.context == self.account.context, account != self.account { self.account = account }
    }

    var feeds: (any SocialFeeds)? { session.feeds }
    var outbox: (any SocialOutbox)? { session.outbox }

    func version(of feed: SocialFeed) -> Int {
        let audience = feed.displaysPosts || feed == .blocks || feed == .mutes ? audience : 0
        return feedVersions[feed, default: 0] + audience
    }

    func version(of kind: SocialRecordKind) -> Int { recordVersions[kind, default: 0] }

    func touch(_ feed: SocialFeed) { feedVersions[feed, default: 0] += 1 }

    private func touch(_ kind: SocialRecordKind) { recordVersions[kind, default: 0] += 1 }

    /// Every list of posts may show something else now.
    func reload() { audience += 1 }

    // MARK: Observation

    func watchMessages() async {
        guard let feeds else { return }
        do {
            for try await page in feeds.observe(.conversations) {
                guard !Task.isCancelled else { return }
                let unread =
                    page.entries.filter {
                        if case .conversation(let conversation) = $0 { return conversation.unread }
                        return false
                    }.count
                if unreadConversations != unread { unreadConversations = unread }
            }
        } catch {}
    }

    func observe() async {
        async let known: Void = observeRelationships()
        async let opened: Void = observeDisplayStates()
        if let outbox {
            for await items in outbox.observe() {
                guard !Task.isCancelled else { break }
                let left = Set(items.map(\.id))
                for sent in pending where !left.contains(sent.id) && !sent.failed { finished(sent.action) }
                show(items)
            }
        }
        _ = await (known, opened)
    }

    private func observeRelationships() async {
        guard let feeds else { return }
        do {
            for try await records in feeds.records(.relationship, id: nil, as: Relationship.self) {
                guard !Task.isCancelled else { return }
                let told = Dictionary(records.map { ($0.id, $0.value) }) { _, new in new }
                learn(told.filter { relationships[$0.key] != $0.value })
            }
        } catch {}
    }

    private func observeDisplayStates() async {
        guard let feeds else { return }
        do {
            for try await states in feeds.observeDisplayStates() {
                guard !Task.isCancelled else { return }
                openedContentWarnings = Set(states.filter { $0.value.isContentOpen }.keys)
                shownMedia = Set(states.filter { $0.value.isMediaShown }.keys)
            }
        } catch {}
    }

    private func finished(_ action: PendingSocialAction) {
        switch action {
        case .favourite(_, let enabled): if enabled { touch(.favourites) }
        case .follow: touch(.following(account.accountID))
        }
    }

    // MARK: Relationships

    /// Reads the relationships with `ids` in one request and keeps them.
    func loadRelationships(_ ids: [String]) async throws {
        let others = ids.filter { $0 != account.accountID }
        guard !others.isEmpty else { return }
        let start = Date.now
        await keep(try await client.relationships(others), askedAt: start)
    }

    /// Keeps what a request told that was made at `start`, or with none what a change led to.
    func keep(_ values: [String: Relationship], askedAt start: Date = .distantFuture) async {
        learn(values.filter { relationshipTimes[$0.key, default: .distantPast] <= start })
        try? await feeds?.save(
            values.map { SocialRecord(id: $0.key, value: $0.value) }, as: .relationship, replacing: false,
            unlessSavedSince: start)
    }

    private func learn(_ values: [String: Relationship]) {
        guard !values.isEmpty else { return }
        for id in values.keys { relationshipTimes[id] = .now }
        relationships.merge(values) { _, new in new }
    }

    func change(_ action: RelationshipAction, of id: String) async throws {
        await keep([id: try await client.changeRelationship(id, action: action)])
        switch action {
        case .block, .mute: await changed(.audience)
        case .unblock: await release(id, from: .blocks)
        case .unmute: await release(id, from: .mutes)
        case .removeFollower: await drop(id, from: .followers(account.accountID))
        case .follow, .unfollow: touch(.following(account.accountID))
        case .subscribe, .unsubscribe, .setNote, .deleteNote: break
        }
    }

    func showBoosts(_ show: Bool, by id: String) async throws {
        await keep([id: try await client.showBoosts(show, by: id)])
        await session.changed(.relationship)
    }

    private func release(_ id: String, from feed: SocialFeed) async {
        await drop(id, from: feed)
        await session.changed(.audience)
    }

    /// Takes one entry out of a feed without reading the feed again.
    private func drop(_ id: String, from feed: SocialFeed) async {
        guard let feeds, (try? await feeds.remove(id, from: feed)) != nil else { return touch(feed) }
    }

    func pending(_ action: PendingSocialAction) -> PendingSocialItem? {
        queue(of: action.target).item
    }

    private func queue(of target: String) -> QueuedAction {
        if let action = queued[target] { return action }
        let action = QueuedAction()
        action.item = pending.last { $0.action.target == target }
        queued[target] = action
        return action
    }

    private func show(_ items: [PendingSocialItem]) {
        pending = items
        let ids = Set(items.map(\.id))
        if pendingFailures.contains(where: { !ids.contains($0.key) }) {
            pendingFailures = pendingFailures.filter { ids.contains($0.key) }
        }
        let newest = Dictionary(items.map { ($0.action.target, $0) }) { _, last in last }
        for (target, action) in queued where action.item != newest[target] { action.item = newest[target] }
    }

    func retry(_ item: PendingSocialItem) async { await settle(item) { try await $0.retry(item.id) } }

    func discard(_ item: PendingSocialItem) async { await settle(item) { try await $0.discard(item.id) } }

    private func settle(_ item: PendingSocialItem, _ change: (any SocialOutbox) async throws -> Void) async {
        guard let outbox else { return }
        pendingFailures[item.id] = nil
        do { try await change(outbox) } catch {
            if pending.contains(where: { $0.id == item.id }) { pendingFailures[item.id] = socialError(error) }
        }
    }

    func follow(_ id: String, enabled: Bool) async throws {
        if let outbox {
            try await outbox.enqueue(.follow(id, enabled: enabled))
        } else {
            try await change(enabled ? .follow : .unfollow, of: id)
        }
    }

    /// What a list offers for an account that follows the reader; nil until the relationship is known, and for an
    /// account that is blocked or whose follow is on its way.
    func followBack(_ id: String) -> FollowBack? {
        guard id != account.accountID, pending(.follow(id, enabled: true)) == nil, let known = relationships[id],
            !known.blocking
        else { return nil }
        return known.following ? .following : known.requested ? .requested : .offered
    }

    // MARK: Conversations

    func markRead(_ id: String) async throws -> Conversation {
        if let feeds { return try await feeds.markRead(id) }
        let conversation = try await client.conversation(id, markRead: true)
        touch(.conversations)
        return conversation
    }

    func hide(_ id: String) async throws {
        if let feeds {
            try await feeds.hide(id)
        } else {
            try await client.hideConversation(id)
            touch(.conversations)
        }
    }

    // MARK: Posts

    /// Opens the content warning of the post `id`, or closes it again, on every screen that shows the post.
    func toggleContentWarning(of id: String) {
        if openedContentWarnings.remove(id) == nil { openedContentWarnings.insert(id) }
        saveDisplayState(of: id)
    }

    /// Shows the hidden media of the post `id`, or hides them again, on every screen that shows the post.
    func toggleMedia(of id: String) {
        if shownMedia.remove(id) == nil { shownMedia.insert(id) }
        saveDisplayState(of: id)
    }

    private func saveDisplayState(of id: String) {
        let state = PostDisplayState(
            isContentOpen: openedContentWarnings.contains(id), isMediaShown: shownMedia.contains(id))
        Task { [feeds] in try? await feeds?.saveDisplayState(state, of: id) }
    }

    func favourite(_ post: Post, enabled: Bool) async throws {
        if let outbox {
            try await outbox.enqueue(.favourite(post, enabled: enabled))
        } else {
            try await apply(enabled ? .favourite : .unfavourite, to: post)
        }
    }

    @discardableResult
    func apply(_ action: PostAction, to post: Post) async throws -> Post? {
        let page = try await client.changePost(post, action: action)
        await changed(.post(page))
        switch action {
        case .bookmark: touch(.bookmarks)
        case .unbookmark: await drop(post.id, from: .bookmarks)
        case .favourite: touch(.favourites)
        case .unfavourite: await drop(post.id, from: .favourites)
        case .pin, .unpin:
            touch(.accountPosts(account.accountID, .posts))
            touch(.accountPosts(account.accountID, .replies))
        default: break
        }
        return page.posts.first { $0.id == post.id }
    }

    func delete(_ id: String) async throws {
        try await client.deletePost(id)
        await changed(.deleted(id))
    }

    // MARK: Account

    func changed(_ change: SocialChange) async {
        switch change {
        case .audience, .filters: audience += 1
        case .post, .deleted, .profile, .relationship, .notificationRequests: break
        }
        await session.changed(change)
    }

    /// `key` identifies the attempt: a form keeps it while its content stays the same, so that a retry after a lost
    /// answer does not repeat the change.
    func perform(_ action: CommunityAction, key: String = UUID().uuidString) async throws {
        try await client.updateCommunity(action, key: key)
        switch action {
        case .request(let kind, let id, _):
            answered.insert(id)
            try? await feeds?.forget(kind.records, id: id)
            answers += 1
            if kind == .notifications { await changed(.notificationRequests) }
        case .followRequest(let id, let accept):
            answers += 1
            await drop(id, from: .followRequests)
            if accept { touch(.followers(account.accountID)) }
        case .tag:
            touch(.tags)
            await session.changed(.relationship)
        case .saveList, .deleteList:
            touch(.lists)
        case .member(let list, let id, let add):
            if add { touch(.members(list)) } else { await drop(id, from: .members(list)) }
            touch(.list(list))
            touch(.lists)
        case .markAnnouncementRead(let id):
            readAnnouncements.insert(id)
            touch(.announcements)
        case .saveFilter, .deleteFilter:
            touch(.filters)
            await changed(.filters)
        }
    }
}

/// The newest queued action on one post or account.
@Observable private final class QueuedAction {
    var item: PendingSocialItem?
}

enum FollowBack { case offered, following, requested }

extension SocialFeed {
    var displaysPosts: Bool {
        switch self {
        case .posts, .accountPosts, .hashtag, .bookmarks, .favourites, .list, .eventBoard: true
        case .accounts, .followedAccounts, .tags, .followers, .following, .conversations, .members, .blocks, .mutes,
            .followRequests:
            false
        }
    }
}

/// A new query or refresh supersedes every previous page request, including cancelled searches.
@Observable
final class SocialResults {
    /// As long a list as one refresh reads again.
    static let maxPages = 10

    private(set) var entries: [SocialEntry] = []
    private(set) var pinnedIDs = Set<String>()
    private(set) var mutes: [String: MuteDetails] = [:]
    private(set) var cursor: String?
    private(set) var loading = false
    private(set) var error: String?
    private(set) var retryMore = false
    /// The pages read since the reader opened the feed. A refresh reads as many, so that it never cuts the list.
    private(set) var pages = 0
    /// The pages the list had when its place was kept, until they are read again.
    private var keptPages = 1
    private var generation = 0
    @ObservationIgnored private var feed: SocialFeed?
    @ObservationIgnored private var loadedVersion: Int?

    /// Shows the stored feed at once and reads the newest page beside it. Coming back to a list that is still current
    /// keeps the pages and the row the reader left.
    func follow(_ feed: SocialFeed, using model: SocialModel, restoring place: ListPlace?) async {
        if self.feed != feed { reset(to: feed) }
        if pages == 0 { keptPages = place?.pages ?? 1 }
        let current =
            loadedVersion == model.version(of: feed)
            && (pages > 1 || place.map { place in entries.contains { $0.id == place.position.anchorID } } == true)
        async let first: Void = current ? () : load(feed, using: model)
        if let feeds = model.feeds {
            do {
                for try await page in feeds.observe(feed) {
                    guard !Task.isCancelled else { break }
                    // The store may let the list go while another screen covers it.
                    let isGone = page.entries.isEmpty && page.nextCursor == nil && !entries.isEmpty
                    show(page)
                    if isGone, pages > 0, !loading { await load(feed, using: model) }
                }
            } catch {
                if !Task.isCancelled { self.error = socialError(error) }
            }
        }
        await first
    }

    private func reset(to feed: SocialFeed) {
        generation += 1
        self.feed = feed
        loadedVersion = nil
        pages = 0
        loading = false
        error = nil
        show(SocialPage(entries: []))
    }

    private func show(_ page: SocialPage) {
        entries = page.entries
        pinnedIDs = page.pinnedIDs
        mutes = page.mutes
        cursor = page.nextCursor
    }

    func load(_ feed: SocialFeed, using model: SocialModel, more: Bool = false) async {
        if more, loading || cursor == nil { return }
        generation += 1
        let current = generation
        let version = model.version(of: feed)
        error = nil
        loading = true
        retryMore = more
        defer { if current == generation { loading = false } }
        let count = min(max(pages, keptPages), Self.maxPages)
        do {
            let read: Int
            if let feeds = model.feeds {
                read = try await feeds.load(feed, cursor: more ? cursor : nil, pages: count)
                guard current == generation, !Task.isCancelled else { return }
            } else if more {
                let page = try await model.client.page(feed, cursor: cursor)
                guard current == generation, !Task.isCancelled else { return }
                var all = SocialPage(entries: entries, nextCursor: cursor)
                all.pinnedIDs = pinnedIDs
                all.mutes = mutes
                all.append(page)
                show(all)
                read = 1
            } else {
                let newest = try await model.client.newest(count, of: feed)
                guard current == generation, !Task.isCancelled else { return }
                show(newest.page)
                read = newest.count
            }
            if more {
                pages += read
            } else {
                pages = read
                keptPages = 1
                loadedVersion = version
            }
        } catch {
            if current == generation, !Task.isCancelled { self.error = socialError(error) }
        }
    }
}

func socialError(_ error: any Error) -> String {
    switch error {
    case TimelineLoadError.problem(let title, _): title
    case let rejection as PostRejection: rejection.text
    case TimelineLoadError.notFound: String(localized: "This item is no longer available.")
    case TimelineLoadError.rateLimited(let seconds?): String(localized: "Try again in \(seconds) seconds.")
    case TimelineLoadError.rateLimited: String(localized: "Too many requests. Try again later.")
    case TimelineLoadError.invalidAnswer: String(localized: "The server returned an unexpected response.")
    default: String(localized: "Could not complete the request. Check your connection and try again.")
    }
}

extension PostReaction {
    var tapAction: PostAction? {
        if me { return .unreact }
        return canReact ? .react(name) : nil
    }
}

extension PendingSocialItem {
    var enabled: Bool? {
        guard !failed else { return nil }
        switch action {
        case .favourite(_, let enabled), .follow(_, let enabled): return enabled
        }
    }
}

enum CommunityRoute: Sendable, Hashable, Codable {
    case announcementHistory
    case announcement(String)
    case overview, blocks, mutes, tags, follows, notifications, interactions, announcements, reports, filters
    case notificationRequest(String)
    case lists, moderation
    case list(String)
    case members(String)
    case addMember(String)
}

extension ContentLink {
    func route(mentions: [String: String]?) -> SocialRoute? {
        guard let url else { return nil }
        switch kind {
        case .mention:
            return mentions?[href].map(SocialRoute.profile)
        case .hashtag:
            let name = url.lastPathComponent
            guard !name.isEmpty, !name.contains("/"), name != ".", name != ".." else { return nil }
            return .hashtag(name)
        case .url: return nil
        }
    }
}

extension Account {
    var remoteProfile: Bool { handle?.dropFirst().contains("@") == true }
}

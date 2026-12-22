import Domain
import Foundation
import Observation

/// A reader's open destinations contain IDs only. The same account in another window has its own stack.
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
    case thread(String)
    case conversation(String)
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
        guard let encoded = try? JSONEncoder().encode(paths) else { return "{}" }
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
    let account: SignedInAccount
    let client: any SocialService
    private let session: SocialSession
    private(set) var revision = 0
    private(set) var pending: [PendingSocialItem] = []
    private(set) var unreadConversations = 0

    func watchMessages() async {
        guard let feeds else { return }
        do {
            for try await page in feeds.observe(.conversations) {
                guard !Task.isCancelled else { return }
                unreadConversations =
                    page.entries.filter {
                        if case .conversation(let conversation) = $0 { return conversation.unread }
                        return false
                    }.count
            }
        } catch {}
    }

    var feeds: (any SocialFeeds)? { session.feeds }
    var outbox: (any SocialOutbox)? { session.outbox }

    func observe() async {
        guard let outbox else { return }
        for await items in outbox.observe() {
            guard !Task.isCancelled else { return }
            if !Set(pending.map(\.id)).isSubset(of: items.map(\.id)) { reload() }
            pending = items
        }
    }

    func pending(_ action: PendingSocialAction) -> PendingSocialItem? {
        pending.last { $0.action.target == action.target }
    }

    func markRead(_ id: String) async throws -> Conversation {
        if let feeds { return try await feeds.markRead(id) }
        return try await client.conversation(id, markRead: true)
    }

    func hide(_ id: String) async throws {
        if let feeds { try await feeds.hide(id) } else { try await client.hideConversation(id) }
    }

    func follow(_ id: String, enabled: Bool) async throws {
        if let outbox {
            try await outbox.enqueue(.follow(id, enabled: enabled))
        } else {
            _ = try await client.changeRelationship(id, action: enabled ? .follow : .unfollow)
            await changed(.relationship)
        }
    }

    func favourite(_ post: Post, enabled: Bool) async throws {
        if let outbox {
            try await outbox.enqueue(.favourite(post, enabled: enabled))
        } else {
            try await apply(enabled ? .favourite : .unfavourite, to: post)
        }
    }

    init(account: SignedInAccount, session: SocialSession) {
        self.account = account
        self.session = session
        client = session.service
    }

    func changed(_ change: SocialChange) async {
        revision += 1
        await session.changed(change)
    }

    func reload() { revision += 1 }

    func perform(_ action: CommunityAction) async throws {
        try await client.updateCommunity(action, key: UUID().uuidString)
        switch action {
        case .request(.notifications, _, _):
            await changed(.notificationRequests)
        case .tag, .followRequest, .saveFilter, .deleteFilter:
            await changed(.relationship)
        default:
            reload()
        }
    }

    @discardableResult
    func apply(_ action: PostAction, to post: Post) async throws -> Post? {
        let page = try await client.changePost(post, action: action)
        await changed(.post(page))
        return page.posts.first { $0.id == post.id }
    }

    func delete(_ id: String) async throws {
        try await client.deletePost(id)
        await changed(.deleted(id))
    }
}

extension SocialFeed {
    var displaysPosts: Bool {
        switch self {
        case .posts, .accountPosts, .hashtag, .bookmarks, .favourites, .list: true
        case .accounts, .tags, .followers, .following, .conversations, .members, .blocks, .mutes, .followRequests: false
        }
    }
}

/// A new query or refresh supersedes every previous page request, including cancelled searches.
@Observable
final class SocialResults {
    private(set) var entries: [SocialEntry] = []
    private(set) var pinnedIDs = Set<String>()
    private(set) var mutes: [String: MuteDetails] = [:]
    private(set) var cursor: String?
    private(set) var loading = false
    private(set) var error: String?
    private(set) var retryMore = false
    private var generation = 0
    @ObservationIgnored private var lastLoad: (feed: SocialFeed, revision: Int)?

    func follow(_ feed: SocialFeed, using model: SocialModel, restoring position: ReadingPosition?) async {
        // Fetching page one replaces all older pages. Reattach the observer without
        // deleting the row the reader is returning to when the feed has not changed.
        let returning =
            position.map { position in
                lastLoad?.feed == feed && lastLoad?.revision == model.revision
                    && entries.contains { $0.id == position.anchorID }
            } ?? false
        async let first: Void = returning ? () : load(feed, using: model)
        if let feeds = model.feeds {
            do {
                for try await page in feeds.observe(feed) {
                    guard !Task.isCancelled else { break }
                    entries = page.entries
                    pinnedIDs = page.pinnedIDs
                    mutes = page.mutes
                    cursor = page.nextCursor
                }
            } catch {
                if !Task.isCancelled { self.error = socialError(error) }
            }
        }
        await first
    }

    func load(_ feed: SocialFeed, using model: SocialModel, more: Bool = false) async {
        if more, loading || cursor == nil { return }
        generation += 1
        let current = generation
        let revision = model.revision
        error = nil
        loading = true
        retryMore = more
        defer { if current == generation { loading = false } }
        do {
            if let feeds = model.feeds {
                try await feeds.load(feed, cursor: more ? cursor : nil)
                if !more, current == generation, !Task.isCancelled { lastLoad = (feed, revision) }
                return
            }
            let page = try await model.client.page(feed, cursor: more ? cursor : nil)
            guard current == generation, !Task.isCancelled else { return }
            if !more {
                lastLoad = (feed, revision)
                entries.removeAll()
                pinnedIDs = page.pinnedIDs
            }
            if !more { mutes = [:] }
            mutes.merge(page.mutes) { _, new in new }
            var ids = Set(entries.map(\.id))
            entries += page.entries.filter { ids.insert($0.id).inserted }
            cursor = more && cursor == page.nextCursor ? nil : page.nextCursor
        } catch {
            if current == generation, !Task.isCancelled { self.error = socialError(error) }
        }
    }

    func remove(_ id: String) { entries.removeAll { $0.id == id } }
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

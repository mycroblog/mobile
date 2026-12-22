import Foundation

/// The authenticated reader's state travels with each cached post. Older cache entries omit it.
public struct PostActions: Codable, Hashable, Sendable {
    public var favourited: Bool
    public var boosted: Bool
    public var bookmarked: Bool
    public var pinned: Bool?
    public var muted: Bool?
    public var reaction: String?
    public var mentionLinks: [String: String]?
    public var requiresReplyApproval: Bool?
    public var requiresQuoteApproval: Bool?
    public var requiresBoostApproval: Bool?
    public var pendingBoost: Bool?
    public var approval: String?
    public var allowsQuote: Bool?
    public var quotedPostID: String?
    public var quoteState: String?
    public var rules: [String: PostRule]?
    public let allowsBoost: Bool
    public let allowsReply: Bool
    public let mentions: [String: String]

    public init(
        favourited: Bool, boosted: Bool, bookmarked: Bool, allowsBoost: Bool, allowsReply: Bool,
        mentions: [String: String]
    ) {
        self.favourited = favourited
        self.boosted = boosted
        self.bookmarked = bookmarked
        self.allowsBoost = allowsBoost
        self.allowsReply = allowsReply
        self.mentions = mentions
    }
}

public struct PostPoll: Codable, Hashable, Sendable {
    public struct Option: Codable, Hashable, Sendable {
        public let title: String
        public let votes: Int?

        public init(title: String, votes: Int?) {
            self.title = title
            self.votes = votes
        }
    }

    public let id: String
    public let options: [Option]
    public let multiple: Bool
    public let voted: Bool
    public let ownVotes: [Int]
    public let expired: Bool
    public let expiresAt: Date?
    public let votes: Int
    /// How many accounts voted, when the server knows.
    public var voters: Int?

    public init(
        id: String, options: [Option], multiple: Bool, voted: Bool, ownVotes: [Int], expired: Bool, expiresAt: Date?,
        votes: Int
    ) {
        self.id = id
        self.options = options
        self.multiple = multiple
        self.voted = voted
        self.ownVotes = ownVotes
        self.expired = expired
        self.expiresAt = expiresAt
        self.votes = votes
    }

    public func isClosed(now: Date = .now) -> Bool { expired || (expiresAt ?? .distantFuture) <= now }

    /// Whether the reader can still vote.
    public func isOpen(now: Date = .now) -> Bool { !isClosed(now: now) && !voted }

    /// The part of the voters that chose the option at `index`, or of the votes where the server does not know the
    /// voters; nil while the poll hides its results.
    public func share(of index: Int) -> Double? {
        guard options.indices.contains(index), let count = options[index].votes else { return nil }
        let total = multiple ? voters ?? votes : votes
        return total > 0 ? min(1, Double(count) / Double(total)) : 0
    }

    public func accepts(_ choices: Set<Int>, now: Date = .now) -> Bool {
        isOpen(now: now) && !choices.isEmpty
            && (multiple || choices.count == 1) && choices.allSatisfy { options.indices.contains($0) }
    }
}

public enum ProfileScope: Hashable, Sendable, Codable {
    case posts, replies, media, links, articles
    case tagged(String)
}

public enum SocialFeed: Hashable, Sendable, Codable {
    case accounts(String)
    /// The accounts that match among those the reader follows. A server before 0.4.1 searches all.
    case followedAccounts(String)
    case posts(String)
    case tags(String)
    case hashtag(String)
    case accountPosts(String, ProfileScope = .posts)
    case followers(String)
    case following(String)
    case bookmarks, favourites, conversations
    case list(String)
    case members(String)
    case blocks, mutes, followRequests
    case eventBoard(String)
}

public struct Conversation: Hashable, Sendable, Identifiable {
    public let id: String
    public let accounts: [Account]
    public let latest: TimelineItem
    public var unread: Bool

    public init(id: String, accounts: [Account], latest: TimelineItem, unread: Bool) {
        self.id = id
        self.accounts = accounts
        self.latest = latest
        self.unread = unread
    }
}

public enum SocialEntry: Hashable, Sendable, Identifiable {
    case account(Account)
    case post(TimelineItem)
    case tag(name: String, count: Int64)
    case conversation(Conversation)

    public var id: String {
        switch self {
        case .account(let account): account.id
        case .post(let item): item.id
        case .tag(let name, _): name
        case .conversation(let conversation): conversation.id
        }
    }
}

public struct MuteDetails: Codable, Hashable, Sendable {
    public let hideNotifications: Bool
    public let expiresAt: Date?

    public init(hideNotifications: Bool, expiresAt: Date?) {
        self.hideNotifications = hideNotifications
        self.expiresAt = expiresAt
    }
}

public struct SocialPage: Sendable, Equatable {
    public var mutes: [String: MuteDetails] = [:]
    /// Profile pins belong to the feed, including when the viewer cannot see the author's pin flag.
    public var pinnedIDs: Set<String> = []
    /// Includes the original status of each boost, before the UI resolves it.
    public var records: PostPage?
    public var entries: [SocialEntry]
    public var nextCursor: String?

    public init(entries: [SocialEntry], nextCursor: String? = nil, records: PostPage? = nil) {
        self.records = records
        self.entries = entries
        self.nextCursor = nextCursor
    }

    /// Adds the page read with `nextCursor`. A cursor that comes back unchanged ends the list.
    public mutating func append(_ older: SocialPage) {
        var ids = Set(entries.map(\.id))
        entries += older.entries.filter { ids.insert($0.id).inserted }
        pinnedIDs.formUnion(older.pinnedIDs)
        mutes.merge(older.mutes) { _, new in new }
        if let more = older.records {
            records?.posts += more.posts
            records?.accounts += more.accounts
            records?.entryIDs += more.entryIDs
            records?.nextCursor = more.nextCursor
        }
        nextCursor = nextCursor == older.nextCursor ? nil : older.nextCursor
    }
}

public struct AccountProfile: Codable, Equatable, Sendable {
    /// The editable source stays out of the store: only the server's current answer may be edited.
    private enum CodingKeys: String, CodingKey {
        case details, account, bio, followers, following, locked, sourceName, sourceBio
    }

    public var details = ProfileDetails()
    public var editor: ProfileDraft?
    public let account: Account
    public let bio: [ContentBlock]
    public let followers: Int?
    public let following: Int?
    public let locked: Bool
    public let sourceName: String
    public let sourceBio: String?

    public init(
        account: Account, bio: [ContentBlock], followers: Int?, following: Int?, locked: Bool, sourceName: String,
        sourceBio: String?
    ) {
        self.account = account
        self.bio = bio
        self.followers = followers
        self.following = following
        self.locked = locked
        self.sourceName = sourceName
        self.sourceBio = sourceBio
    }
}

public struct Relationship: Codable, Sendable, Hashable {
    public let following: Bool
    public let requested: Bool
    public var showBoosts = true
    public let followsYou: Bool
    public let muting: Bool
    public let blocking: Bool
    /// The settings of the mute, or nil while they are unknown: the answer of the server to another change than a mute
    /// tells `muting` alone.
    public var mute: MuteDetails?

    public let note: String
    public let subscribed: Bool

    public init(
        following: Bool, requested: Bool, followsYou: Bool, muting: Bool, blocking: Bool, note: String = "",
        subscribed: Bool = false
    ) {
        self.note = note
        self.subscribed = subscribed
        self.following = following
        self.requested = requested
        self.followsYou = followsYou
        self.muting = muting
        self.blocking = blocking
    }
}

public enum RelationshipAction: Hashable, Sendable {
    case follow, unfollow, block, unblock, unmute
    case mute(seconds: Int, hideNotifications: Bool)
    case subscribe, unsubscribe, removeFollower
    case setNote(String)
    case deleteNote
}

public struct PostSource: Sendable {
    public var text: String
    public var warning: String
    /// Empty when the post has none.
    public var language: String

    public init(text: String, warning: String, language: String) {
        self.text = text
        self.warning = warning
        self.language = LanguageNames.chosen(language) ?? ""
    }
}

public enum PostAction: Sendable {
    case favourite, unfavourite, boost, unboost, bookmark, unbookmark
    case pin, unpin, muteThread, unmuteThread
    case react(String)
    case unreact
    case policy(String, PostRule)
    case vote(poll: String, choices: [Int])
    case edit(PostSource)
}

/// What the server lists for the reader.
public protocol FeedService: Sendable {
    func page(_ feed: SocialFeed, cursor: String?) async throws -> SocialPage
    func conversation(_ id: String, markRead: Bool) async throws -> Conversation
    func hideConversation(_ id: String) async throws
}

public protocol SocialService: FeedService, CommunityService, DraftService, PostDetailService, ModerationService {
    func preview(_ id: String) async throws -> TimelineItem
    func featuredTags(_ id: String) async throws -> [ProfileTag]
    func suggestedAccounts() async throws -> [Account]
    func canSearchPosts() async throws -> Bool
    func profile(_ id: String?) async throws -> AccountProfile
    func editProfile(_ original: ProfileDraft, changes: ProfileDraft) async throws -> AccountProfile
    func organizedEvents(_ id: String) async throws -> [EventInfo]
    func relationship(_ id: String) async throws -> Relationship
    /// The relationships with `ids`, by account ID. An account the server leaves out has no entry.
    func relationships(_ ids: [String]) async throws -> [String: Relationship]
    func changeRelationship(_ id: String, action: RelationshipAction) async throws -> Relationship
    func source(_ id: String) async throws -> PostSource
    func changePost(_ post: Post, action: PostAction) async throws -> PostPage
    func deletePost(_ id: String) async throws
    func reportRules() async throws -> [ReportRule]
    func reportPosts(account: String, cursor: String?) async throws -> PostPage
    func report(_ report: ReportDraft, key: String) async throws
}

public enum SocialChange: Sendable {
    case post(PostPage)
    case deleted(String)
    case profile, notificationRequests
    /// Whom the reader follows, and what of them Home shows. It hides nothing that is stored.
    case relationship
    /// A block, a mute or a muted server began or ended. What the store knows of them decides what it shows.
    case audience
    /// A keyword filter, which only the server can apply, changed.
    case filters
}

public enum SocialRefresh: Sendable, Equatable {
    case reconnect, announcements, notificationRequests
}

extension FeedService {
    /// The newest `count` pages of `feed` as one, and how many of them exist: a refresh keeps the length of the list
    /// the reader had loaded.
    public func newest(_ count: Int, of feed: SocialFeed) async throws -> (page: SocialPage, count: Int) {
        var result = try await page(feed, cursor: nil)
        var read = 1
        while read < count, let cursor = result.nextCursor {
            result.append(try await page(feed, cursor: cursor))
            read += 1
        }
        return (result, read)
    }
}

/// What the store keeps of an account besides its feeds.
public enum SocialRecordKind: String, Sendable, Hashable {
    case relationship, profile, lists, tags, filters, announcements
    /// One event by its ID, and the lists of the upcoming ones, of the past ones and of those the reader organizes.
    case event, events, pastEvents, ownEvents
    /// The open voice rooms, and those that the reader hosted.
    case voiceRooms, pastVoiceRooms
    /// What waits for the reader's answer.
    case notificationRequests, interactionRequests
    case reports, moderation, announcementHistory
    /// The servers that the reader mutes, by domain, as far as they are known here.
    case mutedServers
}

public struct SocialRecord<Value: Codable & Equatable & Sendable>: Equatable, Sendable {
    public let id: String
    public let value: Value

    public init(id: String, value: Value) {
        self.id = id
        self.value = value
    }
}

public protocol SocialFeeds: Sendable {
    func refreshes(for target: SocialRefresh) async -> AsyncStream<Void>
    func observe(_ feed: SocialFeed) -> AsyncThrowingStream<SocialPage, any Error>
    /// The post `id`, now and after every change; nil while the store does not have it.
    func observe(post id: String) -> AsyncThrowingStream<TimelineItem?, any Error>
    /// What the reader opened of the posts, by post ID, now and after every change.
    func observeDisplayStates() -> AsyncThrowingStream<[String: PostDisplayState], any Error>
    func saveDisplayState(_ state: PostDisplayState, of postID: String) async throws
    /// Reads the page at `cursor`, or the newest `pages` pages without one. Returns how many pages it read.
    @discardableResult func load(_ feed: SocialFeed, cursor: String?, pages: Int) async throws -> Int
    /// Who the stored posts and lists say that `id` is.
    func account(_ id: String) async -> Account?
    /// Takes one entry out of a stored feed, after the server did.
    func remove(_ id: String, from feed: SocialFeed) async throws
    /// The records of `kind`, or only the one with `id`, in the order of the server.
    func records<Value: Codable & Equatable & Sendable>(
        _ kind: SocialRecordKind, id: String?, as type: Value.Type
    ) -> AsyncThrowingStream<[SocialRecord<Value>], any Error>
    /// Writes `records`, but not over one that was saved after `start`, when these were asked for. With `replacing`, they
    /// are all there is of `kind`.
    func save<Value: Codable & Equatable & Sendable>(
        _ records: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool, unlessSavedSince start: Date
    ) async throws
    /// Forgets one record, after the server said that it is gone.
    func forget(_ kind: SocialRecordKind, id: String) async throws
    func markRead(_ id: String) async throws -> Conversation
    func hide(_ id: String) async throws
}

extension SocialFeeds {
    /// Writes `records` whatever the store has of them.
    public func save<Value: Codable & Equatable & Sendable>(
        _ records: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool
    ) async throws {
        try await save(records, as: kind, replacing: replacing, unlessSavedSince: .distantFuture)
    }
}

/// A service bound to a single account and its cache.
public struct SocialSession: Sendable {
    public let service: any SocialService
    public let feeds: (any SocialFeeds)?
    public let outbox: (any SocialOutbox)?
    public let changed: @Sendable (SocialChange) async -> Void

    public init(
        service: any SocialService, feeds: (any SocialFeeds)? = nil, outbox: (any SocialOutbox)? = nil,
        changed: @escaping @Sendable (SocialChange) async -> Void
    ) {
        self.service = service
        self.feeds = feeds
        self.outbox = outbox
        self.changed = changed
    }
}

public protocol SocialAccounts: Sendable {
    func social(for account: SignedInAccount) -> SocialSession?
}

import Domain
import Foundation

@testable import Features

/// A social service over lists of accounts in pages of two, without a store. What a test does not need fails.
@MainActor
final class StubSocial: SocialService {
    var people: [String] = []
    var requests: [String] = []
    var keys: [String] = []
    var relationshipRequests: [[String]] = []
    var fails = false
    var sourceLanguage = "en"
    var following = Set<String>()
    /// Runs while a request for relationships waits for its answer, which tells what was true before.
    var duringRelationships: () async throws -> Void = {}
    var changes: [String] = []
    var feeds: StubFeeds?
    var outbox: (any SocialOutbox)?
    /// What the server answers to a read of a profile.
    var readProfile: () async throws -> AccountProfile = { throw TimelineLoadError.unreachable }
    /// The actions on posts that reached the server, by their names.
    var postActions: [String] = []
    /// The post as the server answers it to an action on it.
    var changedPost: (Post, PostAction) -> Post = { post, _ in post }

    static let account = SignedInAccount(
        origin: URL(string: "https://example.org")!, accountID: "me", username: "me", displayName: "Me")

    var model: SocialModel {
        SocialModel(
            account: Self.account,
            session: SocialSession(service: self, feeds: feeds, outbox: outbox, changed: { _ in }))
    }

    static func person(_ id: String) -> Account { Account(id: id, displayName: [], handle: "@" + id, avatar: nil) }

    private nonisolated func unused<Value>() throws -> Value { throw TimelineLoadError.invalidAnswer }

    @MainActor func page(_ feed: SocialFeed, cursor: String?) async throws -> SocialPage {
        requests.append(cursor ?? "newest")
        if fails { throw TimelineLoadError.unreachable }
        let start = cursor.flatMap(Int.init) ?? 0
        let page = people.dropFirst(start).prefix(2).map { SocialEntry.account(Self.person($0)) }
        return SocialPage(entries: page, nextCursor: start + 2 < people.count ? String(start + 2) : nil)
    }

    @MainActor func relationships(_ ids: [String]) async throws -> [String: Relationship] {
        relationshipRequests.append(ids)
        let known = following
        try await duringRelationships()
        return Dictionary(uniqueKeysWithValues: ids.map { ($0, Self.relationship(following: known.contains($0))) })
    }

    static func relationship(following: Bool) -> Relationship {
        Relationship(following: following, requested: false, followsYou: false, muting: false, blocking: false)
    }

    @MainActor func changeRelationship(_ id: String, action: RelationshipAction) async throws -> Relationship {
        changes.append(id)
        if case .follow = action { return Self.relationship(following: true) }
        return Self.relationship(following: false)
    }

    @MainActor func changePost(_ post: Post, action: PostAction) async throws -> PostPage {
        postActions.append(String(describing: action))
        let post = changedPost(post, action)
        return PostPage(posts: [post], accounts: [Self.person("author")], entryIDs: [post.id], nextCursor: nil)
    }

    @MainActor func updateCommunity(_ action: CommunityAction, key: String) async throws {
        keys.append(key)
        if fails { throw TimelineLoadError.unreachable }
    }

    func preview(_ id: String) async throws -> TimelineItem { try unused() }
    func featuredTags(_ id: String) async throws -> [ProfileTag] { try unused() }
    func suggestedAccounts() async throws -> [Account] { try unused() }
    func canSearchPosts() async throws -> Bool { try unused() }
    @MainActor func profile(_ id: String?) async throws -> AccountProfile { try await readProfile() }
    func editProfile(_ original: ProfileDraft, changes: ProfileDraft) async throws -> AccountProfile { try unused() }
    func organizedEvents(_ id: String) async throws -> [EventInfo] { try unused() }
    func relationship(_ id: String) async throws -> Relationship { try unused() }
    func conversation(_ id: String, markRead: Bool) async throws -> Conversation { try unused() }
    func hideConversation(_ id: String) async throws { try unused() as Void }
    @MainActor func source(_ id: String) async throws -> PostSource {
        PostSource(text: "On the server", warning: "", language: sourceLanguage)
    }
    func deletePost(_ id: String) async throws { try unused() as Void }
    func reportRules() async throws -> [ReportRule] { try unused() }
    func reportPosts(account: String, cursor: String?) async throws -> PostPage { try unused() }
    func report(_ report: ReportDraft, key: String) async throws { try unused() as Void }

    func notificationRequestSummary() async throws -> (accounts: Int64, notifications: Int64) { try unused() }
    func notificationRequest(_ id: String) async throws -> AccountRequest { try unused() }
    func requestedNotifications(_ id: String, cursor: String?) async throws -> ItemsPage<NotificationItem> {
        try unused()
    }
    func memberships(account: String) async throws -> [AccountList] { try unused() }
    func listInfo(_ id: String) async throws -> AccountList { try unused() }
    func tagInfo(_ name: String) async throws -> TagInfo { try unused() }
    func showBoosts(_ show: Bool, by account: String) async throws -> Relationship { try unused() }
    func announcement(_ id: String) async throws -> ServerAnnouncement { try unused() }
    func announcementHistory(cursor: String?) async throws -> ItemsPage<ServerAnnouncement> { try unused() }
    func lists() async throws -> [AccountList] { try unused() }
    func followedTags() async throws -> [FollowedTag] { try unused() }
    func filters() async throws -> [KeywordRule] { try unused() }
    func announcements() async throws -> [ServerAnnouncement] { try unused() }
    func requests(_ kind: AccountRequestKind, cursor: String?) async throws -> ItemsPage<AccountRequest> {
        try unused()
    }
    func reports(cursor: String?) async throws -> ItemsPage<FiledReport> { try unused() }

    func details(_ id: String, request: PostDetailRequest, cursor: String?) async throws -> PostDetailPage {
        try unused()
    }
    func revokeQuote(_ id: String, quoteID: String) async throws { try unused() as Void }

    func moderation(cursor: String?) async throws -> ItemsPage<ModerationDecision> { try unused() }
    func appealAction(_ id: String, text: String, key: String) async throws -> ModerationDecision { try unused() }
    func hookAppeal(_ id: String) async throws -> AppealResult { try unused() }
    func appealRefusal(_ id: String, post: String, comment: String, key: String) async throws -> AppealResult {
        try unused()
    }

    func saveDraftVersion(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> DraftVersion {
        try unused()
    }
    func composerEmojis() async throws -> [ComposerEmoji] { try unused() }
    func articleImage(_ file: URL, mime: String) async throws -> String { try unused() }
    func mediaPreview(_ id: String) async throws -> URL? { try unused() }
    func postingDefaults() async throws -> PostingDefaults { try unused() }
    func sharedDraft(_ link: SharedLink, as account: SignedInAccount, defaults: PostingDefaults) async throws
        -> PostDraft
    { try unused() }
    func drafts(scheduled: Bool?, cursor: String?) async throws -> ItemsPage<SavedDraft> { try unused() }
    func serverDraft(_ id: String) async throws -> SavedDraft { try unused() }
    func deleteDraft(_ id: String) async throws { try unused() as Void }
    func unscheduleDraft(_ id: String) async throws { try unused() as Void }
    func articleSource(_ post: Post) async throws -> PostDraft { try unused() }
    func preview(_ draft: PostDraft) async throws -> ArticlePreview { try unused() }
}

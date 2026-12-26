import Domain
import Foundation
import Observation

/// What the user decided about the notifications of this device.
public enum PushPermission: Sendable {
    case notAsked, allowed, denied
}

/// The context that one window shows, and what it keeps of its screens. The window holds it.
@Observable
final class ShownContext {
    var context: ReaderContext?
    let screens = KeptScreens()
}

/// The readers of the app: the server read without an account, the signed-in accounts, and the models of their
/// timelines and threads, each keyed by its context (ADR-0007 §3). Which of them a window shows is the window's own
/// state. The app owns one and passes it to every scene (ADR-0009 §6).
@Observable
public final class ReaderSession {
    /// The server read without an account, or nil when none is.
    public private(set) var server: ChosenServer?
    /// The signed-in accounts, in the order they were added.
    public private(set) var accounts: [SignedInAccount] = [] {
        didSet {
            voiceCalls.keepSignedIn(accounts)
            for account in accounts { socialModels[account.context]?.update(account) }
        }
    }

    /// Names this launch of the app, which a scene that the system restores was not shown in.
    let launch = UUID().uuidString
    let voiceCalls = VoiceCalls()
    let navigationPreferences = NavigationPreferences()
    let displayPreferences = DisplayPreferences()

    func serverNavigation(in context: ReaderContext?) -> ServerNavigation? {
        if let account = account(of: context) { return account.navigation }
        return server?.context == context ? server?.navigation : nil
    }

    func navigationOrder(in context: ReaderContext?) -> NavigationOrder {
        navigationPreferences.order(in: context, server: serverNavigation(in: context))
    }

    func navigationLayout(in context: ReaderContext?, compact: Bool) -> NavigationLayout {
        let metadata = serverNavigation(in: context)
        let activeVoice = voiceCalls.current?.account.context == context && context != nil
        return navigationOrder(in: context).layout(
            compact: compact, offered: publicTimelines(in: context), metadata: metadata,
            signedIn: account(of: context)?.needsSignIn == false, activeVoice: activeVoice)
    }
    /// The timelines that answered 404 for the server read without an account; their destinations are hidden.
    public var unavailableTimelines: Set<PublicTimeline> {
        server.map { unavailable[$0.context] ?? [] } ?? []
    }
    /// The accounts whose need to sign in again the user put off in this launch.
    public private(set) var postponedSignIns: Set<String> = []

    @ObservationIgnored public let instanceLookup: any InstanceLookup
    @ObservationIgnored public let accountManager: (any ReaderAccounts)?
    @ObservationIgnored let outbox: (any PostOutbox)?
    @ObservationIgnored private var composers: [String: PostComposer] = [:]
    @ObservationIgnored private let sync: (any ReaderSync)?
    @ObservationIgnored private let serverStore: any ServerSelection
    @ObservationIgnored private var socialModels: [ReaderContext: SocialModel] = [:]
    @ObservationIgnored private var emojiCatalogs: [ReaderContext: EmojiCatalog] = [:]
    @ObservationIgnored private var notificationModels: [ReaderContext: NotificationsModel] = [:]
    @ObservationIgnored private var timelineModels: [TimelineKey: TimelineModel] = [:]
    @ObservationIgnored private var threadModels: [ThreadKey: ThreadModel] = [:]
    /// The threads of `threadModels`, the one asked for last at the end.
    @ObservationIgnored private var recentThreads: [ThreadKey] = []
    /// More threads than a window keeps open at once.
    private static let maxThreadModels = 32
    @ObservationIgnored private var refreshedAt: Date?
    @ObservationIgnored private var prunedAt = Date.now
    private var unavailable: [ReaderContext: Set<PublicTimeline>] = [:]

    private struct ThreadKey: Hashable {
        let context: ReaderContext
        let postID: String
    }

    private struct TimelineKey: Hashable {
        let context: ReaderContext
        let timeline: PublicTimeline
    }

    /// A session that remembers its server in `serverStore`, keeps its timelines in step with `sync` (none, and no
    /// timeline is read, when the store could not be opened), looks up servers with `instanceLookup`, and signs in
    /// with `accountManager`. It restores the server chosen last and the accounts.
    public init(
        instanceLookup: any InstanceLookup,
        sync: (any ReaderSync)?,
        serverStore: any ServerSelection,
        accountManager: (any ReaderAccounts)? = nil,
        outbox: (any PostOutbox)? = nil
    ) {
        self.instanceLookup = instanceLookup
        self.sync = sync
        self.serverStore = serverStore
        self.accountManager = accountManager
        self.outbox = outbox
        server = serverStore.load()
        if let accountManager {
            accounts = accountManager.accounts()
            Task { [weak self, accountManager] in
                for await accounts in accountManager.updates() {
                    guard let self else { return }
                    if accounts != self.accounts { self.accounts = accounts }
                }
            }
        }
    }

    /// Asks for the permission to show notifications, while iOS has not asked yet.
    public var requestPush: (() -> Void)?
    /// Applies the topics of push notifications that this device chose.
    public var pushTopicsChanged: (() -> Void)?
    /// Shows how many notifications of the accounts on the screen wait to be read, outside the app.
    public var showUnread: (([ReaderContext: Int]) -> Void)?
    /// How many notifications of each signed-in account are unread, as far as they were counted.
    private(set) var unreadCounts: [ReaderContext: Int] = [:]

    public func countedUnread(_ counts: [ReaderContext: Int]) {
        if counts != unreadCounts { unreadCounts = counts }
    }

    /// Whether an account other than the one of `context` has unread notifications.
    func hasUnreadElsewhere(than context: ReaderContext?) -> Bool {
        accounts.contains { $0.context != context && !$0.needsSignIn && unreadCounts[$0.context, default: 0] > 0 }
    }

    /// Told which stored notifications of an account are read, to take them away outside the app.
    public var showRead: ((Set<String>, ReaderContext) -> Void)?
    /// What the user decided about notifications, or nil in a build that receives none.
    public var pushPermission: PushPermission?
    /// Whether the drafts and unsent posts of this device could not be opened, which leaves nothing to post with.
    public var postingUnavailable = false
    /// The screen that the windows open on, in place of the one they had.
    public var startScreen: StartScreen?
    @ObservationIgnored public var makeVoiceMedia: (@MainActor () -> any VoiceMedia)?

    struct NotificationDestination: Equatable {
        let context: ReaderContext
        let id: String?
        let tap = UUID()
    }

    var pendingNotification: NotificationDestination?
    @ObservationIgnored var openingWindowForTap: UUID?

    public func openNotification(in context: ReaderContext, id: String?) {
        guard let account = account(of: context) else { return }
        if account.needsSignIn {
            askToSignInAgain = account.id
            return
        }
        pendingNotification = NotificationDestination(context: context, id: id)
    }

    // MARK: What a window shows

    /// The context a window shows, from what it saved (an account's ID, or ``readerSelection``): that account, the
    /// server read without an account, or else the first account, or else the server; nil when there is neither.
    public func shownContext(saved: String) -> ReaderContext? {
        if let account = accounts.first(where: { $0.id == saved }) { return account.context }
        if saved == Self.readerSelection, let server { return server.context }
        return accounts.first?.context ?? server?.context
    }

    /// What a window saves to show the server read without an account.
    public static let readerSelection = "reader"

    /// The signed-in account of `context`, or nil for the server read without an account.
    public func account(of context: ReaderContext?) -> SignedInAccount? {
        guard let context, context.isSignedIn else { return nil }
        return accounts.first { $0.context == context }
    }

    /// The public timelines whose destinations are shown for the server read without an account, in the order of
    /// ADR-0002 §6.
    public var publicTimelines: [PublicTimeline] {
        publicTimelines(in: server?.context)
    }

    /// The public timelines whose destinations are shown for `context`, in the order of ADR-0002 §6.
    public func publicTimelines(in context: ReaderContext?) -> [PublicTimeline] {
        guard let context else { return [] }
        let offered: [PublicTimeline]
        if context.isSignedIn {
            guard let account = account(of: context), !account.needsSignIn else { return [] }
            offered = account.publicTimelines
        } else {
            offered = server?.context == context ? server?.publicTimelines ?? [] : []
        }
        return offered.filter { !(unavailable[context]?.contains($0) ?? false) }
    }

    // MARK: The server read without an account

    /// Reads `address` from now on, whose instance is `instance`.
    public func choose(_ address: ServerAddress, instance: Instance) {
        let chosen = ChosenServer(
            context: ReaderContext(server: address), publicTimelines: instance.publicTimelinesForReaders,
            navigation: instance.navigation)
        if chosen.context != server?.context { unavailable[chosen.context] = nil }
        server = chosen
        serverStore.save(chosen)
    }

    /// Asks the chosen server again what it offers, and keeps what it says. A failure keeps what was known.
    public func refreshInstance() async {
        guard let server, let address = ServerAddress(parsing: server.context.origin.absoluteString),
            let instance = try? await instanceLookup.instance(at: address),
            self.server?.context == server.context
        else { return }
        let updated = ChosenServer(
            context: server.context, publicTimelines: instance.publicTimelinesForReaders,
            navigation: instance.navigation)
        guard updated != self.server else { return }
        self.server = updated
        serverStore.save(updated)
    }

    /// Cuts the stored timelines to their limit (ADR-0008 §3); the app calls it at launch.
    public func prune() async {
        prunedAt = .now
        try? await sync?.prune()
    }

    /// How long the lists may grow while the app is used.
    static let pruneInterval: TimeInterval = 10 * 60

    /// Cuts the lists that grew since the last time, but none near where a window is in it. A window on screen calls it
    /// from time to time.
    func pruneIfDue(now: Date = .now) async {
        guard now.timeIntervalSince(prunedAt) >= Self.pruneInterval else { return }
        prunedAt = now
        for context in accounts.map(\.context) + [server?.context].compactMap({ $0 }) {
            try? await sync(of: context)?.prune(keeping: placesInUse(in: context), in: context)
        }
    }

    /// The entries of the lists of `context` where a window is, and the posts whose threads were opened last.
    private func placesInUse(in context: ReaderContext) -> Set<String> {
        var places = Set(windows.compactMap(\.window).flatMap { $0.screens.places(in: context) })
        // A group of notifications is no entry of the store, but its members are.
        for group in NotificationGroup.rows(notificationModels[context]?.snapshot.items ?? [], mentions: false)
        where places.contains(group.id) { places.formUnion(group.items.map(\.id)) }
        for (key, model) in timelineModels where key.context == context {
            if let position = model.savedPosition { places.insert(position.anchorID) }
        }
        return places.union(recentThreads.filter { $0.context == context }.map(\.postID))
    }

    // MARK: Accounts

    /// Starts a sign-in to the server at `origin`: the page to open in the browser.
    public func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest {
        guard let accountManager else { throw .unsupportedServer }
        return try await accountManager.beginSignIn(to: origin)
    }

    /// Whether `url` is the redirect that a sign-in comes back to.
    public func isSignInCallback(_ url: URL) -> Bool {
        accountManager?.isSignInCallback(url) ?? false
    }

    /// Ends the sign-in that waits for `callback`. Signing in to the server read without an account replaces its
    /// reader context: the server is no longer read without the account, and what was kept of it is deleted.
    public func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount {
        guard let accountManager else { throw .mismatchedCallback }
        let account = try await accountManager.finishSignIn(callback: callback)
        await signedIn(account)
        return account
    }

    /// Goes on with the sign-in that failed after the server had accepted it, without the browser.
    func retrySignIn() async throws(SignInError) -> SignedInAccount {
        guard let accountManager else { throw .mismatchedCallback }
        let account = try await accountManager.retrySignIn()
        await signedIn(account)
        return account
    }

    func abandonSignIn() async {
        await accountManager?.abandonSignIn()
    }

    /// What follows a sign-in, through the browser or the test seam.
    public func signedIn(_ account: SignedInAccount) async {
        accounts = accountManager?.accounts() ?? accounts
        postponedSignIns.remove(account.id)
        unavailable[account.context] = nil
        forgetModels(of: account.context)
        if let server, server.context.origin == account.origin {
            self.server = nil
            serverStore.save(nil)
            forgetModels(of: server.context)
            try? await sync?.forget(server.context)
        }
    }

    /// Signs `account` out and leaves nothing of it (ADR-0007 §6). Throws, and keeps the account, when it cannot be
    /// removed from this device.
    public func signOut(_ account: SignedInAccount) async throws {
        if let call = voiceCalls.current, call.account.id == account.id { call.stop(notify: true) }
        composers = composers.filter { $0.value.account.id != account.id }
        forgetModels(of: account.context)
        try await accountManager?.signOut(account)
        navigationPreferences.save(nil, in: account.context)
        displayPreferences[account.context] = nil
        emoji(of: account).frequent.forget()
        emojiCatalogs[account.context] = nil
        accounts = accountManager?.accounts() ?? []
        unavailable[account.context] = nil
        postponedSignIns.remove(account.id)
    }

    /// The accounts that have to sign in again and that the user has not put off in this launch.
    public var accountsToSignInAgain: [SignedInAccount] {
        let tapped = accounts.filter { $0.needsSignIn && $0.id == askToSignInAgain }
        return tapped
            + accounts.filter { $0.needsSignIn && $0.id != askToSignInAgain && !postponedSignIns.contains($0.id) }
    }

    /// The account whose notification was tapped although it has to sign in again: it is asked first, even when the
    /// user had put it off.
    private var askToSignInAgain: String?

    /// Puts off signing `account` in again until the next launch.
    public func postponeSignIn(of account: SignedInAccount) {
        postponedSignIns.insert(account.id)
        if askToSignInAgain == account.id { askToSignInAgain = nil }
    }

    /// How long what the servers said is taken as current.
    static let refreshInterval: TimeInterval = 5 * 60

    /// Reads the accounts and the server read without one again, unless that happened a moment ago; the app calls it
    /// when it opens and whenever it comes back.
    public func refreshIfStale(now: Date = .now) async {
        if let refreshedAt, abs(now.timeIntervalSince(refreshedAt)) < Self.refreshInterval { return }
        refreshedAt = now
        async let instance: Void = refreshInstance()
        await refreshAccounts()
        await instance
    }

    /// Reads the accounts again and sends the revocations that waited.
    public func refreshAccounts() async {
        await accountManager?.sendPendingRevocations()
        await accountManager?.refreshAccounts()
        accounts = accountManager?.accounts() ?? accounts
    }

    private func forgetModels(of context: ReaderContext) {
        for (key, model) in timelineModels where key.context == context { model.stopFollowing() }
        timelineModels = timelineModels.filter { $0.key.context != context }
        notificationModels[context] = nil
        socialModels[context] = nil
        emojiCatalogs[context] = nil
        threadModels = threadModels.filter { $0.key.context != context }
        recentThreads.removeAll { $0.context == context }
    }

    // MARK: Models

    /// Windows editing the same draft share its changes and close together when it is sent.
    func composer(for account: SignedInAccount, draft: PostDraft) -> PostComposer? {
        guard let outbox, !account.needsSignIn, self.account(of: account.context) == account else { return nil }
        if let composer = composers[draft.id], composer.account.id == account.id { return composer }
        let composer = PostComposer(account: account, outbox: outbox, draft: draft) { [weak self] in
            self?.composers[draft.id] = nil
        }
        composers[draft.id] = composer
        return composer
    }

    private func sync(of context: ReaderContext) -> (any ReaderSync)? {
        if context.isSignedIn {
            guard let account = account(of: context), !account.needsSignIn else { return nil }
            return accountManager?.sync(of: account)
        }
        return server?.context == context ? sync : nil
    }

    /// What every picker of `account` chooses from.
    func emoji(of account: SignedInAccount) -> EmojiCatalog {
        if let catalog = emojiCatalogs[account.context] { return catalog }
        let catalog = EmojiCatalog(frequent: FrequentEmoji(key: account.context.key))
        emojiCatalogs[account.context] = catalog
        return catalog
    }

    /// Reads the emoji of Unicode before the first picker opens, behind all other work of the start.
    public func prepareEmoji() {
        Task.detached(priority: .utility) { _ = await EmojiLibrary.shared.value }
    }

    func social(in context: ReaderContext?) -> SocialModel? {
        guard let context, let account = account(of: context), !account.needsSignIn else { return nil }
        if let model = socialModels[context] { return model }
        guard let social = (accountManager as? any SocialAccounts)?.social(for: account) else { return nil }
        let model = SocialModel(account: account, session: social, emoji: emoji(of: account))
        socialModels[context] = model
        return model
    }

    /// The unread notifications of `context` and of what the other windows show, or nil until each of them was read
    /// from the store. No stream tells of the other accounts.
    func unreadNotifications(in context: ReaderContext?) -> [ReaderContext: Int]? {
        windows.removeAll { $0.window == nil }
        var counts: [ReaderContext: Int] = [:]
        for shown in Set(windows.compactMap { $0.window?.context } + [context].compactMap { $0 }) {
            guard let model = notifications(in: shown) else { continue }
            guard model.hasReadStore else { return nil }
            counts[shown] = model.unreadCount
        }
        return counts
    }

    /// Knows what `window` shows for as long as the window lives.
    func track(_ window: ShownContext) {
        if !windows.contains(where: { $0.window === window }) { windows.append(WeakWindow(window: window)) }
    }

    private struct WeakWindow { weak var window: ShownContext? }
    @ObservationIgnored private var windows: [WeakWindow] = []

    /// The same account's windows share a list and an unread count, but choose their own notification.
    func notifications(in context: ReaderContext) -> NotificationsModel? {
        guard let account = account(of: context), !account.needsSignIn else { return nil }
        if let model = notificationModels[context] { return model }
        guard let sync = accountManager?.sync(of: account) else { return nil }
        let model = NotificationsModel(context: context, sync: sync) { [weak self] in self?.showRead?($0, context) }
        notificationModels[context] = model
        return model
    }

    /// The model of `timeline` of the server read without an account; see ``model(of:in:)``.
    public func model(of timeline: PublicTimeline) -> TimelineModel? {
        server.flatMap { model(of: timeline, in: $0.context) }
    }

    /// The model of `timeline` of `context`, kept while the session lives so that rebuilding a destination keeps its
    /// state; nil when `context` is neither the server read nor an account, or no store could be opened.
    public func model(of timeline: PublicTimeline, in context: ReaderContext) -> TimelineModel? {
        guard timeline != .home || context.isSignedIn, let sync = sync(of: context) else { return nil }
        let key = TimelineKey(context: context, timeline: timeline)
        if let model = timelineModels[key] { return model }
        let model = TimelineModel(timeline: timeline, context: context, sync: sync) { [weak self] in
            self?.timelineIsUnavailable(timeline, in: context)
        }
        timelineModels[key] = model
        return model
    }

    /// The model of the thread of the post `postID` of the server read without an account; see
    /// ``threadModel(of:in:)``.
    public func threadModel(of postID: String) -> ThreadModel? {
        server.flatMap { threadModel(of: postID, in: $0.context) }
    }

    /// The model of the thread of the post `postID` of `context`, kept with the ones asked for last so that a width
    /// change keeps its place; nil when `context` is neither the server read nor an account, or no store could be opened.
    public func threadModel(of postID: String, in context: ReaderContext) -> ThreadModel? {
        guard let sync = sync(of: context) else { return nil }
        let key = ThreadKey(context: context, postID: postID)
        if recentThreads.last != key {
            recentThreads.removeAll { $0 == key }
            recentThreads.append(key)
        }
        if let model = threadModels[key] { return model }
        let model = ThreadModel(postID: postID, context: context, sync: sync)
        threadModels[key] = model
        if recentThreads.count > Self.maxThreadModels { threadModels[recentThreads.removeFirst()] = nil }
        return model
    }

    private func timelineIsUnavailable(_ timeline: PublicTimeline, in context: ReaderContext) {
        unavailable[context, default: []].insert(timeline)
    }
}

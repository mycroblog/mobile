// The signed-in accounts of the app (ADR-0004, ADR-0007 §3–§6): signing in through the browser, the account bundle
// of each account (its record, its token, its sync), and signing out, which leaves nothing of the account.
import API
import CryptoKit
import Domain
import Foundation
import Synchronization

/// Time the app asks the system for while it refreshes a token; the app's background task.
public typealias BackgroundTime = API.BackgroundTime
/// Who the app is to the servers; tests pass a client registered with my's dynamic registration.
public typealias OAuthConfiguration = API.OAuthConfiguration

extension SignInError {
    init(_ error: any Error) {
        switch error {
        case OAuthError.unreachable, is URLError, TimelineLoadError.unreachable: self = .unreachable
        case OAuthError.unsupportedServer: self = .unsupportedServer
        case OAuthError.denied: self = .denied
        case OAuthError.mismatchedCallback: self = .mismatchedCallback
        case OAuthError.rateLimited(let retryAfter), TimelineLoadError.rateLimited(let retryAfter):
            self = .rateLimited(retryAfter: retryAfter)
        case OAuthError.server(_, let description): self = .refused(description: description)
        default: self = .refused(description: nil)
        }
    }
}

/// The signed-in accounts and everything kept for each: the record in the shared container, the credential in the
/// Keychain, the records of the store. The app owns one.
public final class AccountManager: ReaderAccounts {
    private let directory: AccountDirectory
    private let credentials: CredentialStore
    /// The credentials of accounts that signed out and whose revocation has not reached their server yet.
    private let revocations: CredentialStore
    private let lease: RefreshLease
    private let configuration: OAuthConfiguration
    private let session: URLSession
    let backgroundTime: BackgroundTime
    private let sync: TimelineSync?
    private let pendingSignIn: PendingSignInStore
    private let state = Mutex(State())
    /// Held while the account records are read, changed and saved, so that no change is lost to another.
    private let records = Mutex(())

    /// A sign-in the server accepted that has not become an account here. Its credential waits among the revocations
    /// under `id`, so that it is revoked when the app ends before the sign-in does.
    private struct UnfinishedSignIn {
        let id = UUID().uuidString
        let origin: URL
        let credential: Credential
    }

    private struct State {
        var unfinished: UnfinishedSignIn?
        var socialQueues: [String: SocialQueue] = [:]
        weak var outbox: PostingQueue?
        weak var subscriptions: PushSubscriptions?
        var refreshers: [String: TokenRefresher] = [:]
        var syncs: [String: TimelineSync] = [:]
        var observers: [UUID: AsyncStream<[SignedInAccount]>.Continuation] = [:]
    }

    /// The accounts of the app: their records in `directory`, their credentials in `credentials` and their pending
    /// revocations in `revocations`, refreshed under `lease` with `backgroundTime`, their records in the store of
    /// `sync`. A sign-in asks for `configuration`; `defaultsSuite` keeps a sign-in that waits for its callback.
    public init(
        directory: AccountDirectory = AccountDirectory(),
        credentials: CredentialStore = CredentialStore(),
        revocations: CredentialStore = CredentialStore(service: "dev.mycroblog.app.revocations"),
        lease: RefreshLease = RefreshLease(),
        configuration: OAuthConfiguration = .app,
        session: URLSession = .shared,
        backgroundTime: BackgroundTime = .none,
        sync: TimelineSync?,
        defaultsSuite: String? = nil
    ) {
        self.directory = directory
        self.credentials = credentials
        self.revocations = revocations
        self.lease = lease
        self.configuration = configuration
        self.session = session
        self.backgroundTime = backgroundTime
        self.sync = sync
        pendingSignIn = PendingSignInStore(suiteName: defaultsSuite)
    }

    func attach(_ outbox: PostingQueue) {
        state.withLock { $0.outbox = outbox }
    }

    func attach(_ subscriptions: PushSubscriptions) {
        state.withLock { $0.subscriptions = subscriptions }
    }

    func postingClient(for account: SignedInAccount) -> APIClient {
        APIClient(origin: account.origin, session: session, tokens: tokens(of: account))
    }

    // MARK: The accounts

    /// The signed-in accounts, in the order they were added.
    public func accounts() -> [SignedInAccount] {
        directory.load()
    }

    /// The accounts now and after every change.
    public func updates() -> AsyncStream<[SignedInAccount]> {
        let id = UUID()
        let (stream, continuation) = AsyncStream.makeStream(of: [SignedInAccount].self)
        continuation.yield(accounts())
        state.withLock { $0.observers[id] = continuation }
        continuation.onTermination = { [weak self] _ in
            _ = self?.state.withLock { $0.observers.removeValue(forKey: id) }
        }
        return stream
    }

    private func change(_ body: (inout [SignedInAccount]) -> Void) throws {
        try records.withLock { _ in
            let accounts = try directory.change(body)
            for observer in state.withLock({ Array($0.observers.values) }) { observer.yield(accounts) }
        }
    }

    /// The access token of `account`, one per account in this process so that its refreshes share one request.
    public func tokens(of account: SignedInAccount) -> TokenRefresher {
        state.withLock { tokens(ofKey: account.id, in: &$0) }
    }

    /// The sync of `account`'s timelines, whose requests are the account's; nil when the store could not be opened or
    /// the account is not signed in here.
    public func sync(of account: SignedInAccount) -> TimelineSync? {
        guard let sync else { return nil }
        return state.withLock { state in
            guard accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else { return nil }
            if let accountSync = state.syncs[account.id] { return accountSync }
            let source = RemoteTimelineSource(session: session, tokens: tokens(ofKey: account.id, in: &state))
            let accountSync = TimelineSync(store: sync.store, source: source)
            state.syncs[account.id] = accountSync
            return accountSync
        }
    }

    private func tokens(ofKey key: String, in state: inout State) -> TokenRefresher {
        if let refresher = state.refreshers[key] { return refresher }
        let refresher = TokenRefresher(
            key: key, store: credentials, lease: lease, session: session, backgroundTime: backgroundTime,
            invalidGrant: { [weak self] in self?.needsSignIn(key) })
        state.refreshers[key] = refresher
        return refresher
    }

    private func needsSignIn(_ key: String) {
        try? change { accounts in
            for index in accounts.indices where accounts[index].id == key { accounts[index].needsSignIn = true }
        }
    }

    // MARK: Signing in

    /// Starts a sign-in to the server at `origin`: the page to open in the browser. It is kept until its callback
    /// arrives, also in a later launch of the app when the system ended it meanwhile.
    public func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest {
        // What waited is left among the revocations.
        state.withLock { $0.unfinished = nil }
        let request: AuthorizationRequest
        do {
            request = try await OAuthClient(configuration: configuration, session: session)
                .authorizationRequest(at: origin)
        } catch {
            throw SignInError(error)
        }
        pendingSignIn.save(request)
        return SignInRequest(
            url: request.url,
            callbackHost: request.configuration.redirectURI.host() ?? "",
            callbackPath: request.configuration.redirectURI.path()
        )
    }

    /// Whether `url` is the redirect a sign-in comes back to.
    public func isSignInCallback(_ url: URL) -> Bool {
        OAuthClient(configuration: configuration).isCallback(url)
    }

    /// Ends the sign-in that waits for `callback`, the redirect the server sent the browser to, and adds or updates
    /// the account it signed in.
    public func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount {
        guard let request = pendingSignIn.load() else { throw .mismatchedCallback }
        let credential: Credential
        do {
            credential = try await OAuthClient(configuration: request.configuration, session: session)
                .exchange(callback: callback, of: request)
        } catch {
            if error != .mismatchedCallback { pendingSignIn.save(nil) }
            throw SignInError(error)
        }
        pendingSignIn.save(nil)
        return try await complete(UnfinishedSignIn(origin: request.origin, credential: credential))
    }

    /// Signs in to the server at `origin` with tokens got another way, as a sign-in through the browser would: the
    /// test seam of the UI-flow tests and the integration tests. `clientID` is the client the tokens were issued to.
    public func signIn(
        to origin: URL, accessToken: String, refreshToken: String, clientID: String? = nil,
        expiresAt: Date = .now.addingTimeInterval(3600)
    ) async throws(SignInError) -> SignedInAccount {
        let server: AuthorizationServer
        var configuration = configuration
        if let clientID { configuration.clientID = clientID }
        do {
            server = try await OAuthClient(configuration: configuration, session: session).authorizationServer(
                at: origin)
        } catch {
            throw SignInError(error)
        }
        let tokens = TokenSet(accessToken: accessToken, refreshToken: refreshToken, expiresAt: expiresAt)
        let credential = Credential(server: server, configuration: configuration, tokens: tokens)
        return try await complete(UnfinishedSignIn(origin: origin, credential: credential))
    }

    /// Goes on with the sign-in whose account could not be read or kept.
    public func retrySignIn() async throws(SignInError) -> SignedInAccount {
        guard let signIn = state.withLock({ $0.unfinished }) else { throw .mismatchedCallback }
        return try await complete(signIn)
    }

    /// Gives up the sign-in that waits to go on, and revokes its tokens.
    public func abandonSignIn() async {
        state.withLock { $0.unfinished = nil }
        await sendPendingRevocations()
    }

    private func complete(_ signIn: UnfinishedSignIn) async throws(SignInError) -> SignedInAccount {
        do {
            let account = try await add(signIn)
            state.withLock { $0.unfinished = nil }
            return account
        } catch {
            state.withLock { $0.unfinished = error.canRetry ? signIn : nil }
            try? revocations.save(signIn.credential, as: signIn.id)
            throw error
        }
    }

    private func add(_ signIn: UnfinishedSignIn) async throws(SignInError) -> SignedInAccount {
        let credential = signIn.credential
        let origin = signIn.origin
        let client = APIClient(
            origin: origin, session: session, tokens: FixedAccessToken(credential.tokens.accessToken))
        var account: SignedInAccount
        do {
            account = try await client.signedInAccount()
        } catch is AuthenticationError {
            throw .refused(description: nil)
        } catch {
            throw .accountNotRead
        }
        if let instance = try? await client.instance() {
            account.publicTimelines = instance.publicTimelinesForAccounts
            account.remoteFollowing = instance.remoteFollowing
            account.navigation = instance.navigation
            account.applyRestrictions(of: instance)
            account.postingDefaults = try? await client.postingDefaults(using: instance)
        }
        try save(account, with: signIn)
        return account
    }

    private func save(_ account: SignedInAccount, with signIn: UnfinishedSignIn) throws(SignInError) {
        do {
            // First, so that a credential in use never waits to be revoked.
            try revocations.delete(signIn.id)
            let previous = try credentials.credential(of: account.id)
            try credentials.save(signIn.credential, as: account.id)
            do {
                try change { accounts in
                    if let index = accounts.firstIndex(where: { $0.id == account.id }) {
                        accounts[index] = account
                    } else {
                        accounts.append(account)
                    }
                }
            } catch {
                if let previous {
                    try? credentials.save(previous, as: account.id)
                } else {
                    try? credentials.delete(account.id)
                }
                throw error
            }
        } catch {
            throw .notSaved
        }
    }

    /// Reads each account's profile and what its server offers it again, all at once; an account whose refresh token
    /// expired is marked as needing to sign in again. The app calls it when it opens or comes back.
    public func refreshAccounts() async {
        await withTaskGroup(of: Void.self) { group in
            for account in accounts() where !account.needsSignIn {
                group.addTask { await self.refresh(account) }
            }
        }
    }

    private func refresh(_ asked: SignedInAccount) async {
        // What the server does not answer now stays as it was known last, not as the caller once knew it.
        let account = accounts().first { $0.id == asked.id } ?? asked
        let client = APIClient(origin: account.origin, session: session, tokens: tokens(of: account))
        do {
            var updated = try await client.signedInAccount()
            let instance = try? await client.instance()
            if let instance {
                updated.applyRestrictions(of: instance)
            } else {
                updated.createsEvents = account.createsEvents
                updated.startsVoiceRooms = account.startsVoiceRooms
            }
            updated.publicTimelines = instance?.publicTimelinesForAccounts ?? account.publicTimelines
            updated.remoteFollowing = instance?.remoteFollowing ?? account.remoteFollowing
            updated.navigation = instance?.navigation ?? account.navigation
            updated.postingDefaults = account.postingDefaults
            if let instance, let defaults = try? await client.postingDefaults(using: instance) {
                updated.postingDefaults = defaults
            }
            guard updated.accountID == account.accountID, updated != account else { return }
            let latest = updated
            try? change { accounts in
                // One signed out, or told to sign in again, meanwhile stays so.
                for index in accounts.indices where accounts[index].id == latest.id && !accounts[index].needsSignIn {
                    accounts[index] = latest
                }
            }
        } catch AuthenticationError.signInAgain, AuthenticationError.signedOut {
            // The extension may have already removed an invalid credential. Only the app edits the directory.
            needsSignIn(account.id)
        } catch {
            return
        }
    }

    // MARK: Signing out

    /// Signs `account` out (ADR-0007 §6): queues the revocation of its token and sends it, deletes its credential
    /// and its record, and deletes what the store holds of it. Offline, the revocation is sent later
    /// (``sendPendingRevocations()``) and the rest goes on.
    ///
    /// When its credential or its record cannot be removed, this throws and the account stays as it was.
    public func signOut(_ account: SignedInAccount) async throws {
        let revocation = UUID().uuidString
        if let credential = try? credentials.credential(of: account.id) {
            try? revocations.save(credential, as: revocation)
        }
        do {
            try await forgetLocally(account)
        } catch {
            try? revocations.delete(revocation)
            throw error
        }
        try? await sync?.forget(account.context)
        await sendPendingRevocations()
    }

    private func forgetLocally(_ account: SignedInAccount) async throws {
        let credential = try? credentials.credential(of: account.id)
        try credentials.delete(account.id)
        do {
            // The record first, so that no sync of the account is made again once its sync is dropped.
            try change { accounts in accounts.removeAll { $0.id == account.id } }
        } catch {
            if let credential { try? credentials.save(credential, as: account.id) }
            throw error
        }
        let removed = state.withLock { state in
            state.refreshers[account.id] = nil
            return state.syncs.removeValue(forKey: account.id)
        }
        let outbox = state.withLock { $0.outbox }
        await outbox?.forget(account.context)
        if let queue = state.withLock({ $0.socialQueues.removeValue(forKey: account.id) }) {
            await queue.forget()
        } else {
            try? FileManager.default.removeItem(at: socialFile(account))
        }
        // Revoking the grant ends the server subscription. Remove the relay entry even while offline.
        let subscriptions = state.withLock { $0.subscriptions }
        await subscriptions?.forget(account)
        await removed?.updates.stop()
    }

    /// Sends the revocations queued by signing out; one whose server does not answer stays queued.
    public func sendPendingRevocations() async {
        for key in (try? revocations.keys()) ?? [] {
            if state.withLock({ $0.unfinished?.id == key }) { continue }
            guard let credential = try? revocations.credential(of: key) else {
                try? revocations.delete(key)
                continue
            }
            do {
                try await OAuthClient(configuration: credential.configuration, session: session).revoke(credential)
                try? revocations.delete(key)
            } catch .unreachable, .rateLimited(_) {
                continue
            } catch {
                // The server answered: the token is not one it would keep.
                try? revocations.delete(key)
            }
        }
    }

    /// How many revocations wait for their server.
    public func pendingRevocationCount() -> Int {
        ((try? revocations.keys()) ?? []).count
    }

    /// Deletes every account here without telling their servers: the test seam, before it signs in its own.
    public func forgetAllForTesting() async {
        for account in accounts() {
            try? await forgetLocally(account)
            try? await sync?.forget(account.context)
        }
        for key in (try? credentials.keys()) ?? [] { try? credentials.delete(key) }
        for key in (try? revocations.keys()) ?? [] { try? revocations.delete(key) }
    }
}

/// The sign-in that waits for its callback, in the user defaults: what it holds is of no use without the code that
/// only the callback brings, and the code lasts 60 seconds.
struct PendingSignInStore: Sendable {
    let suiteName: String?
    let key = "PendingSignIn"

    private var defaults: UserDefaults { suiteName.flatMap(UserDefaults.init(suiteName:)) ?? .standard }

    func load() -> AuthorizationRequest? {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(AuthorizationRequest.self, from: $0) }
    }

    func save(_ request: AuthorizationRequest?) {
        if let request, let data = try? JSONEncoder().encode(request) {
            defaults.set(data, forKey: key)
        } else {
            defaults.removeObject(forKey: key)
        }
    }
}

extension AccountManager: SocialAccounts {
    private func socialFile(_ account: SignedInAccount) -> URL {
        let name = SHA256.hash(data: Data(account.id.utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.url.deletingLastPathComponent().appending(path: "Actions/\(name).json")
    }

    func hasSocialWork(_ context: ReaderContext) throws -> Bool {
        guard let account = accounts().first(where: { $0.context == context }) else { return false }
        let file = socialFile(account)
        guard FileManager.default.fileExists(atPath: file.path) else { return false }
        return try !JSONDecoder().decode([PendingSocialItem].self, from: Data(contentsOf: file)).isEmpty
    }

    public func resumeSocialActions() async {
        for account in accounts() where !account.needsSignIn {
            if let queue = social(for: account)?.outbox as? SocialQueue {
                await queue.resume()
            }
        }
    }

    public func social(for account: SignedInAccount) -> SocialSession? {
        guard accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else { return nil }
        let client = postingClient(for: account)
        let changed: @Sendable (SocialChange) async -> Void = { [weak self] change in
            guard let self else { return }
            if case .profile = change { await refresh(account) }
            guard let sync = sync(of: account) else { return }
            switch change {
            case .post(let page):
                try? await sync.apply(.edit(page), to: .home, in: account.context)
            case .deleted(let id):
                try? await sync.apply(.delete(id), to: .home, in: account.context)
            case .notificationRequests:
                try? await sync.refreshNotifications(in: account.context)
            case .profile, .relationship:
                try? await sync.refresh(.home, in: account.context)
            case .audience:
                try? await sync.refresh(.home, in: account.context)
                try? await sync.refreshNotifications(in: account.context)
            case .filters:
                try? await sync.store.expireQuotes(in: account.context)
                try? await sync.refresh(.home, in: account.context)
            }
        }
        let queue = state.withLock { state -> SocialQueue in
            if let queue = state.socialQueues[account.id] { return queue }
            let queue = SocialQueue(file: socialFile(account)) { [weak self] row in
                guard let self, accounts().contains(where: { $0.id == account.id && !$0.needsSignIn }) else {
                    throw CancellationError()
                }
                let client = postingClient(for: account)
                let key = row.id.uuidString
                switch row.action {
                case .favourite(let post, let enabled):
                    let result = try await client.changePost(
                        post, action: enabled ? .favourite : .unfavourite, key: key)
                    if !enabled {
                        try? await sync(of: account)?.store.removeSocial(
                            post.id, from: .favourites, in: account.context)
                    }
                    try Task.checkCancellation()
                    await changed(.post(result))
                case .follow(let id, let enabled):
                    let result = try await client.changeRelationship(
                        id, action: enabled ? .follow : .unfollow, key: key)
                    try? await sync(of: account)?.store.saveSocial(
                        [SocialRecord(id: id, value: result)], as: .relationship, replacing: false,
                        in: account.context)
                    try Task.checkCancellation()
                    // The follow is done and stored. The next one of this account does not wait for the timeline.
                    Task { await changed(.relationship) }
                }
            }
            state.socialQueues[account.id] = queue
            return queue
        }
        let feeds = sync(of: account).map { StoredSocialFeeds(context: account.context, sync: $0, client: client) }
        return SocialSession(service: client, feeds: feeds, outbox: queue, changed: changed)
    }
}

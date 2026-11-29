// The signed-in accounts of the app (ADR-0004, ADR-0007 §3–§6): signing in through the browser, the account bundle
// of each account (its record, its token, its sync), and signing out, which leaves nothing of the account.
import API
import Domain
import Foundation
import Synchronization

/// Time the app asks the system for while it refreshes a token; the app's background task.
public typealias BackgroundTime = API.BackgroundTime
/// Who the app is to the servers; tests pass a client registered with my's dynamic registration.
public typealias OAuthConfiguration = API.OAuthConfiguration

/// A sign-in that waits for the browser: the URL to open, and the callback that ends it.
public struct SignInRequest: Sendable, Hashable {
    /// The authorization page of the server.
    public var url: URL
    /// The host and the path of the claimed https redirect.
    public var callbackHost: String
    public var callbackPath: String
}

/// Why a sign-in failed, as the screen tells it apart.
public enum SignInError: Error, Sendable, Hashable {
    /// The server did not answer.
    case unreachable
    /// The server does not let this app sign in.
    case unsupportedServer
    /// The user declined on the server's page.
    case denied
    /// The answer that came back is not the one of this sign-in (another `state` or issuer), or no sign-in waited.
    case mismatchedCallback
    /// The rate limit was reached; trying again is allowed after `retryAfter` seconds, when the server says.
    case rateLimited(retryAfter: Int?)
    /// The server refused for another reason, which it may describe.
    case refused(description: String?)
    /// The system's browser could not show the server's page, or ended without the user closing it.
    case browserFailed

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
public final class AccountManager: Sendable {
    private let directory: AccountDirectory
    private let credentials: CredentialStore
    /// The credentials of accounts that signed out and whose revocation has not reached their server yet.
    private let revocations: CredentialStore
    private let lease: RefreshLease
    private let configuration: OAuthConfiguration
    private let session: URLSession
    private let backgroundTime: BackgroundTime
    private let sync: TimelineSync?
    private let pendingSignIn: PendingSignInStore
    private let state = Mutex(State())

    private struct State {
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

    private func change(_ body: (inout [SignedInAccount]) -> Void) {
        var accounts = directory.load()
        body(&accounts)
        try? directory.save(accounts)
        for observer in state.withLock({ Array($0.observers.values) }) { observer.yield(accounts) }
    }

    /// The access token of `account`, one per account in this process so that its refreshes share one request.
    public func tokens(of account: SignedInAccount) -> TokenRefresher {
        state.withLock { tokens(ofKey: account.id, in: &$0) }
    }

    /// The sync of `account`'s timelines, whose requests are the account's; nil when the store could not be opened or
    /// the account is not signed in here.
    public func sync(of account: SignedInAccount) -> TimelineSync? {
        guard let sync, accounts().contains(where: { $0.id == account.id }) else { return nil }
        return state.withLock { state in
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
            key: key, store: credentials, lease: lease, session: session, backgroundTime: backgroundTime
        ) { [weak self] in self?.needsSignIn(key) }
        state.refreshers[key] = refresher
        return refresher
    }

    private func needsSignIn(_ key: String) {
        change { accounts in
            for index in accounts.indices where accounts[index].id == key { accounts[index].needsSignIn = true }
        }
    }

    // MARK: Signing in

    /// Starts a sign-in to the server at `origin`: the page to open in the browser. It is kept until its callback
    /// arrives, also in a later launch of the app when the system ended it meanwhile.
    public func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest {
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
        return try await add(credential, at: request.origin)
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
        return try await add(Credential(server: server, configuration: configuration, tokens: tokens), at: origin)
    }

    private func add(_ credential: Credential, at origin: URL) async throws(SignInError) -> SignedInAccount {
        let client = APIClient(
            origin: origin, session: session, tokens: FixedAccessToken(credential.tokens.accessToken))
        var account: SignedInAccount
        do {
            account = try await client.signedInAccount()
        } catch {
            throw SignInError(error)
        }
        account.publicTimelines = (try? await client.instance())?.publicTimelinesForAccounts ?? []
        do {
            try credentials.save(credential, as: account.id)
        } catch {
            throw .refused(description: nil)
        }
        let added = account
        change { accounts in
            if let index = accounts.firstIndex(where: { $0.id == added.id }) {
                accounts[index] = added
            } else {
                accounts.append(added)
            }
        }
        return account
    }

    /// Reads each account's profile and what its server offers it again; an account whose refresh token expired is
    /// marked as needing to sign in again. The app calls it when it opens.
    public func refreshAccounts() async {
        for account in accounts() where !account.needsSignIn {
            let client = APIClient(origin: account.origin, session: session, tokens: tokens(of: account))
            do {
                var updated = try await client.signedInAccount()
                updated.publicTimelines =
                    (try? await client.instance())?.publicTimelinesForAccounts ?? account.publicTimelines
                guard updated.accountID == account.accountID, updated != account else { continue }
                change { accounts in
                    for index in accounts.indices where accounts[index].id == account.id { accounts[index] = updated }
                }
            } catch AuthenticationError.signInAgain {
                needsSignIn(account.id)
            } catch {
                continue
            }
        }
    }

    // MARK: Signing out

    /// Signs `account` out (ADR-0007 §6): queues the revocation of its token and sends it, deletes its credential
    /// and its record, and deletes what the store holds of it. Offline, the revocation is sent later
    /// (``sendPendingRevocations()``) and the rest goes on.
    public func signOut(_ account: SignedInAccount) async {
        if let credential = try? credentials.credential(of: account.id) {
            try? revocations.save(credential, as: UUID().uuidString)
        }
        forgetLocally(account)
        try? await sync?.forget(account.context)
        await sendPendingRevocations()
    }

    private func forgetLocally(_ account: SignedInAccount) {
        try? credentials.delete(account.id)
        // The record first, so that no sync of the account is made again once its sync is dropped.
        change { accounts in accounts.removeAll { $0.id == account.id } }
        state.withLock { state in
            state.refreshers[account.id] = nil
            state.syncs[account.id] = nil
        }
    }

    /// Sends the revocations queued by signing out; one whose server does not answer stays queued.
    public func sendPendingRevocations() async {
        for key in (try? revocations.keys()) ?? [] {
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
            forgetLocally(account)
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

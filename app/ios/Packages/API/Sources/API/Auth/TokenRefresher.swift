// The access token of one account, refreshed as ADR-0007 §4 states: one refresh at a time across every process,
// under the lease, with the Keychain read again once the lease is taken, the new tokens saved as soon as they arrive,
// and background time asked for before the lease is taken.
import Foundation
import Synchronization

/// Gives the access token of an account to the requests made on its behalf.
public protocol AccessTokenProvider: Sendable {
    /// The access token to send, refreshed first when it has expired.
    func accessToken() async throws -> String
    /// A new access token, after the server refused `rejected` (401 `invalid_token`).
    func accessToken(replacing rejected: String) async throws -> String
}

/// Why an account has no access token to give.
public enum AuthenticationError: Error, Sendable, Hashable {
    /// The account has no credential: it signed out.
    case signedOut
    /// Its refresh token expired or was revoked: it has to sign in again (ADR-0007 §4).
    case signInAgain
}

/// Time the process asks the system for, so that it is not suspended in the middle of a refresh: the app's
/// background task, an extension's expiring activity.
public struct BackgroundTime: Sendable {
    /// Begins background time named `name`; `expired` is called when the system ends it before it is ended. Returns
    /// what ends it, which may be called more than once.
    public var begin:
        @Sendable (_ name: String, _ expired: @escaping @Sendable () -> Void) async -> @Sendable () -> Void

    public init(
        begin:
            @escaping @Sendable (_ name: String, _ expired: @escaping @Sendable () -> Void) async ->
            @Sendable () ->
            Void
    ) {
        self.begin = begin
    }

    /// No time asked for: a test, or a process that the system does not suspend.
    public static let none = BackgroundTime { _, _ in {} }
}

/// The access token of the account `key`, whose credential is in `store`.
public actor TokenRefresher: AccessTokenProvider {
    /// How long before its expiry an access token is refreshed instead of sent.
    public static let margin: TimeInterval = 60

    public nonisolated let key: String
    private let store: CredentialStore
    private let lease: RefreshLease
    private let session: URLSession
    private let backgroundTime: BackgroundTime
    private let owner: String
    private let canRefresh: @Sendable () -> Bool
    private let invalidGrant: @Sendable () async -> Void
    private var inFlight: Task<Credential, any Error>?

    /// The token of the account `key` in `store`, refreshed over `session` under `lease` with `backgroundTime`;
    /// `invalidGrant` is called when its refresh token turns out to have expired or been revoked.
    public init(
        key: String,
        store: CredentialStore,
        lease: RefreshLease,
        session: URLSession = .shared,
        backgroundTime: BackgroundTime = .none,
        owner: String = UUID().uuidString,
        canRefresh: @escaping @Sendable () -> Bool = { true },
        invalidGrant: @escaping @Sendable () async -> Void = {}
    ) {
        self.key = key
        self.store = store
        self.lease = lease
        self.session = session
        self.backgroundTime = backgroundTime
        self.owner = owner
        self.canRefresh = canRefresh
        self.invalidGrant = invalidGrant
    }

    /// The credential of the account now, or nil when it has none.
    public func credential() throws -> Credential? {
        try store.credential(of: key)
    }

    public func accessToken() async throws -> String {
        guard let credential = try store.credential(of: key) else { throw AuthenticationError.signedOut }
        if credential.tokens.expiresAt.timeIntervalSinceNow > Self.margin { return credential.tokens.accessToken }
        return try await refreshed(from: credential).tokens.accessToken
    }

    public func accessToken(replacing rejected: String) async throws -> String {
        guard let credential = try store.credential(of: key) else { throw AuthenticationError.signedOut }
        // Another refresh, here or in another process, replaced it already.
        if credential.tokens.accessToken != rejected { return credential.tokens.accessToken }
        return try await refreshed(from: credential).tokens.accessToken
    }

    /// Refreshes the tokens now, whether or not the access token expired, and returns the new credential.
    public func refresh() async throws -> Credential {
        guard let credential = try store.credential(of: key) else { throw AuthenticationError.signedOut }
        return try await refreshed(from: credential)
    }

    /// A credential newer than `stale`: one this process got, or one another process saved meanwhile. Refreshes in
    /// this process share one request.
    private func refreshed(from stale: Credential) async throws -> Credential {
        if let inFlight { return try await inFlight.value }
        let task = Task { try await self.refreshUnderLease(from: stale) }
        inFlight = task
        defer { inFlight = nil }
        return try await task.value
    }

    private func refreshUnderLease(from stale: Credential) async throws -> Credential {
        let expired = Mutex(false)
        let end = await backgroundTime.begin("Refresh the access token") { expired.withLock { $0 = true } }
        defer { end() }
        // Wait for the lease, or for the refresh of the process that holds it.
        let giveUpAt = Date.now.addingTimeInterval(RefreshLease.duration * 2)
        while true {
            guard canRefresh(), !expired.withLock({ $0 }) else { throw CancellationError() }
            if lease.acquire(key, owner: owner) { break }
            try await Task.sleep(for: .milliseconds(500))
            if let current = try store.credential(of: key), current.tokens != stale.tokens { return current }
            if Date.now > giveUpAt { throw OAuthError.unreachable }
        }
        guard let current = try store.credential(of: key) else {
            lease.release(key, owner: owner)
            throw AuthenticationError.signedOut
        }
        if current.tokens != stale.tokens {
            lease.release(key, owner: owner)
            return current
        }
        do {
            guard canRefresh(), !expired.withLock({ $0 }) else { throw CancellationError() }
            let fresh = try await OAuthClient(configuration: current.configuration, session: session).refresh(current)
            // A sign-out in the containing app can delete this item while the extension is refreshing.
            try store.replace(fresh, as: key)
            lease.release(key, owner: owner)
            return fresh
        } catch OAuthError.invalidGrant {
            lease.release(key, owner: owner)
            try? store.delete(key)
            await invalidGrant()
            throw AuthenticationError.signInAgain
        } catch {
            // When the system ended the time, the server may have rotated the token without this process knowing:
            // the lease is left to expire, and the next refresh sends the same refresh token again, which my answers
            // with the same new pair.
            if !expired.withLock({ $0 }) { lease.release(key, owner: owner) }
            throw error
        }
    }
}

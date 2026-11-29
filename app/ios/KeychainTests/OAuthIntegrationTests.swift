import API
import Domain
import Foundation
import XCTest

/// The sign-in, the token refresh and the revocation of the client against a local my (#44, ADR-0004, ADR-0007 §4,
/// §6). The authorization page is approved without a browser (LocalMySignIn), as `yuki` of my's seed, with a client
/// this process registers; the client under test does everything else.
final class OAuthIntegrationTests: XCTestCase {
    static let person = "yuki"

    var origin: URL!
    var configuration: OAuthConfiguration!
    var client: OAuthClient!
    var directory: URL!

    override func setUp() async throws {
        origin = try LocalMySignIn.origin()
        configuration = OAuthConfiguration(
            clientID: try await LocalMySignIn.shared.clientID(),
            redirectURI: LocalMySignIn.redirectURI,
            scope: LocalMySignIn.scope
        )
        client = OAuthClient(configuration: configuration, session: LocalMySignIn.session)
        directory = FileManager.default.temporaryDirectory.appending(path: "OAuthIntegration-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: directory)
    }

    /// A credential of a new sign-in through the client: its authorization request, approved, and its callback
    /// exchanged.
    func signIn() async throws -> Credential {
        let request = try await client.authorizationRequest(at: origin)
        let callback = try await LocalMySignIn.shared.callback(approving: request.url, as: Self.person)
        return try await client.exchange(callback: callback, of: request)
    }

    /// The account of `accessToken`, as the API gives it.
    func account(with accessToken: String) async throws -> SignedInAccount {
        try await APIClient(origin: origin, session: LocalMySignIn.session, tokens: FixedAccessToken(accessToken))
            .signedInAccount()
    }

    /// A Keychain store of its own for one test, and a lease directory of its own; the test is skipped where the
    /// Keychain refuses this process.
    func stores() throws -> (CredentialStore, RefreshLease) {
        try XCTSkipUnless(TestKeychain.isAvailable, TestKeychain.unavailable)
        return (
            CredentialStore(service: "dev.mycroblog.tests.\(UUID().uuidString)", accessGroup: nil),
            RefreshLease(directory: directory.appending(path: "Leases"))
        )
    }

    /// Saves `credential` in `store`, failing with the Keychain's status when it refuses.
    func save(_ credential: Credential, as key: String, in store: CredentialStore) throws {
        do {
            try store.save(credential, as: key)
        } catch {
            throw LocalMySignIn.Failure("the Keychain refused to save the credential: OSStatus \(error.status)")
        }
    }

    func testTheServerOfTheLocalMyIsDiscovered() async throws {
        let server = try await client.authorizationServer(at: origin)

        XCTAssertEqual(server.issuer, "http://localhost:8790")
        XCTAssertEqual(server.tokenEndpoint, origin.appending(path: "oauth/token"))
        XCTAssertEqual(server.revocationEndpoint, origin.appending(path: "oauth/revoke"))
    }

    /// The authorization request carries PKCE S256, and its callback gives tokens of the person who approved it.
    func testSignInExchangesTheCallbackForTokensOfThePerson() async throws {
        let request = try await client.authorizationRequest(at: origin)
        let query = URLComponents(url: request.url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        XCTAssertEqual(query.first { $0.name == "code_challenge_method" }?.value, "S256")
        XCTAssertEqual(query.first { $0.name == "client_id" }?.value, configuration.clientID)
        XCTAssertEqual(query.first { $0.name == "state" }?.value, request.state)

        let callback = try await LocalMySignIn.shared.callback(approving: request.url, as: Self.person)
        XCTAssertTrue(client.isCallback(callback), "\(callback) is not taken as the callback")
        let credential = try await client.exchange(callback: callback, of: request)

        XCTAssertFalse(credential.tokens.accessToken.isEmpty)
        XCTAssertFalse(credential.tokens.refreshToken.isEmpty)
        XCTAssertGreaterThan(credential.tokens.expiresAt, .now)
        XCTAssertEqual(credential.configuration, configuration)
        let account = try await account(with: credential.tokens.accessToken)
        XCTAssertEqual(account.username, Self.person)
        XCTAssertEqual(account.origin, origin)
    }

    /// A callback whose state is another request's is refused before anything is sent.
    func testTheCallbackOfAnotherRequestIsRefused() async throws {
        let request = try await client.authorizationRequest(at: origin)
        let other = try await client.authorizationRequest(at: origin)
        var components = URLComponents(url: LocalMySignIn.redirectURI, resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "code", value: "a-code"),
            URLQueryItem(name: "state", value: other.state),
            URLQueryItem(name: "iss", value: "http://localhost:8790"),
        ]

        XCTAssertThrowsError(try OAuthClient.code(from: components.url!, of: request)) { error in
            XCTAssertEqual(error as? OAuthError, .mismatchedCallback)
        }
    }

    /// A refresh gives new tokens. A spent refresh token sent again while its successor is unused gets the same
    /// successor once more (my ADR-0090 §18); once the successor is used, sending it ends the whole series of tokens
    /// (ADR-0007 §4).
    func testARefreshReplacesTheTokensAndASpentRefreshTokenEndsTheSeries() async throws {
        let credential = try await signIn()

        let refreshed = try await client.refresh(credential)

        XCTAssertNotEqual(refreshed.tokens.accessToken, credential.tokens.accessToken)
        XCTAssertNotEqual(refreshed.tokens.refreshToken, credential.tokens.refreshToken)
        let account = try await account(with: refreshed.tokens.accessToken)
        XCTAssertEqual(account.username, Self.person)

        let replayed = try await client.refresh(credential)
        XCTAssertEqual(replayed.tokens.refreshToken, refreshed.tokens.refreshToken, "a lost refresh forked the series")
        let next = try await client.refresh(refreshed)

        do {
            _ = try await client.refresh(credential)
            XCTFail("a refresh token spent twice over gave tokens")
        } catch {
            XCTAssertEqual(error, .invalidGrant)
        }
        do {
            _ = try await client.refresh(next)
            XCTFail("the series of tokens still refreshes after a spent refresh token was sent")
        } catch {
            XCTAssertEqual(error, .invalidGrant)
        }
    }

    /// Two refreshers of one account with different owners act as two processes (the app and an extension): when both
    /// refresh at once, the lease lets one refresh and the other takes what it saved, so the series of tokens lives on.
    func testTwoProcessesRefreshingAtOnceRefreshOnce() async throws {
        let (store, lease) = try stores()
        let key = "account:1@\(origin.absoluteString)"
        try save(try await signIn(), as: key, in: store)
        defer { try? store.delete(key) }
        // my gives a spent refresh token its successor again, so only the requests show whether both refreshed.
        let counted = TokenRequests()
        let app = TokenRefresher(key: key, store: store, lease: lease, session: counted.session, owner: "app")
        let share = TokenRefresher(key: key, store: store, lease: lease, session: counted.session, owner: "share")

        async let first = app.refresh()
        async let second = share.refresh()
        let (a, b) = try await (first, second)

        XCTAssertEqual(counted.count, 1, "the two processes sent \(counted.count) refreshes")
        XCTAssertEqual(a.tokens, b.tokens, "the two processes hold different tokens")
        XCTAssertEqual(try store.credential(of: key)?.tokens, a.tokens, "the Keychain holds other tokens")
        XCTAssertNil(lease.current(key), "the lease was not released")
        let account = try await account(with: a.tokens.accessToken)
        XCTAssertEqual(account.username, Self.person)
    }

    /// A process that refreshes after another one did takes the saved tokens instead of spending the old refresh token.
    func testAProcessTakesTheTokensAnotherOneRefreshed() async throws {
        let (store, lease) = try stores()
        let key = "account:1@\(origin.absoluteString)"
        try save(try await signIn(), as: key, in: store)
        defer { try? store.delete(key) }
        let app = TokenRefresher(key: key, store: store, lease: lease, session: LocalMySignIn.session, owner: "app")
        let counted = TokenRequests()
        let share = TokenRefresher(key: key, store: store, lease: lease, session: counted.session, owner: "share")
        let held = try await share.accessToken()

        let refreshed = try await app.refresh()
        let token = try await share.accessToken(replacing: held)

        XCTAssertEqual(token, refreshed.tokens.accessToken)
        XCTAssertEqual(counted.count, 0, "the second process refreshed again")
        let account = try await account(with: token)
        XCTAssertEqual(account.username, Self.person)
    }

    /// An access token with less than a minute left is refreshed before it is used.
    func testAnAccessTokenAboutToExpireIsRefreshedFirst() async throws {
        let (store, lease) = try stores()
        let key = "account:1@\(origin.absoluteString)"
        var credential = try await signIn()
        credential.tokens.expiresAt = .now.addingTimeInterval(30)
        try save(credential, as: key, in: store)
        defer { try? store.delete(key) }
        let refresher = TokenRefresher(key: key, store: store, lease: lease, session: LocalMySignIn.session)

        let token = try await refresher.accessToken()

        XCTAssertNotEqual(token, credential.tokens.accessToken)
        XCTAssertEqual(try store.credential(of: key)?.tokens.accessToken, token)
        XCTAssertGreaterThan(try XCTUnwrap(try store.credential(of: key)).tokens.expiresAt, .now.addingTimeInterval(60))
        let account = try await account(with: token)
        XCTAssertEqual(account.username, Self.person)
    }

    /// A request the server refuses with 401 is sent once more with a refreshed access token.
    func testARejectedAccessTokenIsRefreshedAndTheRequestSentAgain() async throws {
        let (store, lease) = try stores()
        let key = "account:1@\(origin.absoluteString)"
        var credential = try await signIn()
        credential.tokens.accessToken = "an-access-token-my-never-gave"
        try save(credential, as: key, in: store)
        defer { try? store.delete(key) }
        let refresher = TokenRefresher(key: key, store: store, lease: lease, session: LocalMySignIn.session)

        let account = try await APIClient(origin: origin, session: LocalMySignIn.session, tokens: refresher)
            .signedInAccount()

        XCTAssertEqual(account.username, Self.person)
        XCTAssertNotEqual(try store.credential(of: key)?.tokens.accessToken, credential.tokens.accessToken)
    }

    /// A refresh token my no longer accepts asks to sign in again: the credential is deleted and the account is told.
    func testARevokedRefreshTokenAsksToSignInAgain() async throws {
        let (store, lease) = try stores()
        let key = "account:1@\(origin.absoluteString)"
        let credential = try await signIn()
        try save(credential, as: key, in: store)
        defer { try? store.delete(key) }
        let told = expectation(description: "the refresher tells of the invalid grant")
        let refresher = TokenRefresher(
            key: key, store: store, lease: lease, session: LocalMySignIn.session,
            invalidGrant: { told.fulfill() }
        )
        try await LocalMySignIn.shared.revoke(credential.tokens.refreshToken)

        do {
            _ = try await refresher.refresh()
            XCTFail("a revoked refresh token gave new tokens")
        } catch {
            XCTAssertEqual(error as? AuthenticationError, .signInAgain)
        }

        await fulfillment(of: [told], timeout: 5)
        XCTAssertNil(try store.credential(of: key), "the credential of a refused refresh token is kept")
        do {
            _ = try await refresher.accessToken()
            XCTFail("a refresher without a credential gave an access token")
        } catch {
            XCTAssertNotNil(error as? AuthenticationError, "\(error) is not an AuthenticationError")
        }
    }

    /// Signing out revokes the tokens at my: the access token stops working and the refresh token is refused.
    func testRevocationEndsTheTokens() async throws {
        let credential = try await signIn()
        let before = try await LocalMySignIn.shared.verifyStatus(of: credential.tokens.accessToken)
        XCTAssertEqual(before, 200)

        try await client.revoke(credential)

        let after = try await LocalMySignIn.shared.verifyStatus(of: credential.tokens.accessToken)
        XCTAssertEqual(after, 401, "the access token still works after the revocation")
        do {
            _ = try await client.refresh(credential)
            XCTFail("a revoked refresh token gave new tokens")
        } catch {
            XCTAssertEqual(error, .invalidGrant)
        }
    }
}

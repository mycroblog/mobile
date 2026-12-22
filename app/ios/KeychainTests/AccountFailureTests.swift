import API
import AppData
import Domain
import Foundation
import Synchronization
import XCTest

/// Signing in, refreshing and signing out when a request or the device fails. The server is intercepted; the Keychain
/// is the one of the hosted app.
final class AccountFailureTests: XCTestCase {
    private let origin = URL(string: "https://server.invalid")!
    private var folder: URL!
    private var directory: AccountDirectory!
    private var credentials: CredentialStore!
    private var revocations: CredentialStore!
    private var session: URLSession!

    override func setUp() async throws {
        try TestKeychain.require()
        let service = "dev.mycroblog.tests.failures." + UUID().uuidString
        folder = URL.temporaryDirectory.appending(component: service)
        directory = AccountDirectory(url: folder.appending(path: "Accounts/accounts.json"))
        credentials = CredentialStore(service: service, accessGroup: nil)
        revocations = CredentialStore(service: service + ".revocations", accessGroup: nil)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountServer.self]
        session = URLSession(configuration: configuration)
        AccountServer.state.withLock { $0 = AccountServer.State() }
    }

    override func tearDown() async throws {
        guard let credentials, let revocations, let session, let folder else { return }
        session.invalidateAndCancel()
        for store in [credentials, revocations] {
            for key in (try? store.keys()) ?? [] { try? store.delete(key) }
        }
        try? FileManager.default.removeItem(at: folder)
    }

    private func manager() -> AccountManager {
        AccountManager(
            directory: directory, credentials: credentials, revocations: revocations,
            lease: RefreshLease(directory: folder.appending(path: "Leases")), session: session, sync: nil)
    }

    private func signIn(_ name: String, to manager: AccountManager) async throws -> SignedInAccount {
        try await manager.signIn(to: origin, accessToken: name, refreshToken: "refresh-" + name)
    }

    private func failure<T>(of work: () async throws -> T) async -> SignInError? {
        do {
            _ = try await work()
            return nil
        } catch { return error as? SignInError }
    }

    func testAProfileThatCannotBeReadIsReadAgainWithoutTheBrowser() async throws {
        let manager = manager()
        AccountServer.state.withLock { $0.failing = ["one"] }

        let failure = await failure { try await self.signIn("one", to: manager) }

        XCTAssertEqual(failure, .accountNotRead)
        XCTAssertTrue(manager.accounts().isEmpty)
        // The sign-in still waits, so its tokens are not revoked yet.
        XCTAssertEqual(manager.pendingRevocationCount(), 1)
        await manager.sendPendingRevocations()
        XCTAssertTrue(AccountServer.state.withLock { $0.revoked.isEmpty })

        AccountServer.state.withLock { $0.failing = [] }
        let account = try await manager.retrySignIn()

        XCTAssertEqual(account.username, "one")
        XCTAssertEqual(manager.accounts(), [account])
        XCTAssertEqual(try credentials.credential(of: account.id)?.tokens.accessToken, "one")
        XCTAssertEqual(manager.pendingRevocationCount(), 0)
        await manager.sendPendingRevocations()
        XCTAssertTrue(AccountServer.state.withLock { $0.revoked.isEmpty })
    }

    func testGivingUpASignInRevokesItsTokens() async throws {
        let manager = manager()
        AccountServer.state.withLock { $0.failing = ["one"] }
        _ = await failure { try await self.signIn("one", to: manager) }

        await manager.abandonSignIn()

        XCTAssertEqual(AccountServer.state.withLock { $0.revoked }, ["refresh-one"])
        XCTAssertEqual(manager.pendingRevocationCount(), 0)
        let failure = await failure { try await manager.retrySignIn() }
        XCTAssertEqual(failure, .mismatchedCallback)
    }

    func testARelaunchRevokesASignInThatNeverEnded() async throws {
        AccountServer.state.withLock { $0.failing = ["one"] }
        _ = await failure { try await self.signIn("one", to: self.manager()) }

        await manager().sendPendingRevocations()

        XCTAssertEqual(AccountServer.state.withLock { $0.revoked }, ["refresh-one"])
    }

    func testAnAccountThatCannotBeSavedIsAFailedSignIn() async throws {
        let manager = manager()
        try FileManager.default.createDirectory(at: directory.url, withIntermediateDirectories: true)

        let failure = await failure { try await self.signIn("one", to: manager) }

        XCTAssertEqual(failure, .notSaved)
        XCTAssertEqual(try credentials.keys(), [])
        try FileManager.default.removeItem(at: directory.url)
        let account = try await manager.retrySignIn()
        XCTAssertEqual(manager.accounts(), [account])
    }

    func testSignInsAtTheSameTimeAllStay() async throws {
        let manager = manager()
        let names = (0..<8).map { "person\($0)" }

        try await withThrowingTaskGroup(of: Void.self) { group in
            for name in names {
                group.addTask { [origin] in
                    _ = try await manager.signIn(to: origin, accessToken: name, refreshToken: name)
                }
            }
            try await group.waitForAll()
        }

        XCTAssertEqual(Set(manager.accounts().map(\.username)), Set(names))
        XCTAssertEqual(directory.load(), manager.accounts())
    }

    func testOneServerThatFailsDoesNotHoldUpTheOthers() async throws {
        let manager = manager()
        _ = try await signIn("one", to: manager)
        _ = try await signIn("two", to: manager)
        AccountServer.state.withLock {
            $0.failing = ["one"]
            $0.displayName = "Renamed"
        }

        await manager.refreshAccounts()

        XCTAssertEqual(manager.accounts().map(\.displayName), ["one", "Renamed"])
    }

    func testASignOutThatCannotBeSavedKeepsTheAccount() async throws {
        let manager = manager()
        let account = try await signIn("one", to: manager)
        // The folder of the list refuses a new file, which an atomic write needs.
        let folder = directory.url.deletingLastPathComponent()
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: folder.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: folder.path) }

        do {
            try await manager.signOut(account)
            XCTFail("the sign-out ended without its record")
        } catch {}

        XCTAssertEqual(manager.accounts(), [account])
        XCTAssertEqual(try credentials.credential(of: account.id)?.tokens.accessToken, "one")
        XCTAssertEqual(manager.pendingRevocationCount(), 0)
    }
}

/// A server whose access tokens are the names of its accounts.
private final class AccountServer: URLProtocol, @unchecked Sendable {
    struct State {
        /// The access tokens whose profile answers 503.
        var failing: Set<String> = []
        var displayName: String?
        var revoked: [String] = []
    }

    static let state = Mutex(State())

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let url = request.url!
        var status = 200
        var body = "{}"
        switch url.path() {
        case "/.well-known/oauth-authorization-server":
            body = """
                {"issuer":"https://server.invalid","authorization_endpoint":"https://server.invalid/authorize",
                "token_endpoint":"https://server.invalid/token","revocation_endpoint":"https://server.invalid/revoke",
                "code_challenge_methods_supported":["S256"],"client_id_metadata_document_supported":true}
                """
        case "/revoke":
            let form = request.httpBody ?? request.httpBodyStream.map(Self.read) ?? Data()
            let items = URLComponents(string: "?" + String(decoding: form, as: UTF8.self))?.queryItems
            let token = items?.first { $0.name == "token" }?.value ?? ""
            Self.state.withLock { $0.revoked.append(token) }
        case "/api/v1/accounts/verify_credentials":
            let name = request.value(forHTTPHeaderField: "Authorization")?.dropFirst("Bearer ".count) ?? ""
            let (fails, shown) = Self.state.withLock { ($0.failing.contains(String(name)), $0.displayName) }
            if fails { status = 503 } else { body = Self.profile(String(name), displayName: shown ?? String(name)) }
        default:
            status = 503
        }
        let response = HTTPURLResponse(
            url: url, statusCode: status, httpVersion: "HTTP/1.1",
            headerFields: ["Content-Type": status == 200 ? "application/json" : "text/plain"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    private static func read(_ stream: InputStream) -> Data {
        stream.open()
        defer { stream.close() }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while case let count = stream.read(&buffer, maxLength: buffer.count), count > 0 {
            data.append(contentsOf: buffer.prefix(count))
        }
        return data
    }

    private static func profile(_ name: String, displayName: String) -> String {
        """
        {"id":"\(name)","username":"\(name)","acct":"\(name)","domain":"server.invalid",
        "uri":"https://server.invalid/users/\(name)","display_name":"\(displayName)","note":"","fields":[],"emojis":[],
        "badges":[],"url":"https://server.invalid/@\(name)","locked":false,"bot":false,
        "created_at":"2026-01-01T00:00:00Z","discoverable":true,"indexable":true,"ai_opt_out":false,
        "feed_enabled":false,"feed_follows_indexable":true,"follows_visibility":"public","attribution_domains":[],
        "source":{"note":"","fields":[]},"posting":{"visibility_ceiling":"public","visibilities":["public"]},
        "permissions":[],"statuses_count":0,"follow_requests_count":0}
        """
    }
}

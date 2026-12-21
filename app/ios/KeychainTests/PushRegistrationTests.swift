import API
import AppData
import Domain
import Foundation
import Synchronization
import XCTest

/// The server and relay are intercepted. Only Keychain storage and the account lifecycle use the hosted app.
final class PushRegistrationTests: XCTestCase {
    func testTokenChangeKeepsTheGrantAndPermissionChangeRemovesAndRestoresIt() async throws {
        try TestKeychain.require()
        let service = "dev.mycroblog.tests.push." + UUID().uuidString
        let directory = URL.temporaryDirectory.appending(component: service)
        let accounts = AccountDirectory(url: directory.appending(path: "accounts.json"))
        let items = CredentialStore(service: service, accessGroup: nil)
        let removals = CredentialStore(service: service + ".deleted", accessGroup: nil)
        let credentials = CredentialStore(service: service + ".credentials", accessGroup: nil)
        let revocations = CredentialStore(service: service + ".revocations", accessGroup: nil)
        let index = directory.appending(path: "push.json")
        let registry = PushRegistry(url: index, items: items)
        let origin = URL(string: "https://server.invalid")!
        let account = SignedInAccount(origin: origin, accountID: "one", username: "aki", displayName: "Aki")
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PushRequests.self]
        let session = URLSession(configuration: config)
        defer {
            session.invalidateAndCancel()
            for store in [items, removals, credentials, revocations] {
                for key in (try? store.keys()) ?? [] { try? store.delete(key) }
            }
            try? FileManager.default.removeItem(at: directory)
        }
        try accounts.save([account])
        let server = AuthorizationServer(
            issuer: origin.absoluteString, authorizationEndpoint: origin, tokenEndpoint: origin, revocationEndpoint: nil
        )
        let tokens = TokenSet(accessToken: "test-access", refreshToken: "test-refresh", expiresAt: .distantFuture)
        try credentials.save(Credential(server: server, configuration: .app, tokens: tokens), as: account.id)
        let manager = AccountManager(
            directory: accounts, credentials: credentials, revocations: revocations,
            lease: RefreshLease(directory: directory.appending(path: "Leases")), session: session, sync: nil)
        let push = PushSubscriptions(
            accounts: manager, registry: registry,
            relay: PushRelay(origin: URL(string: "https://relay.invalid")!, session: session))
        PushRequests.calls.withLock { $0.removeAll() }
        await push.refresh(enabled: true)
        await push.registered(Data([1, 2]))
        let original = try XCTUnwrap(registry.registration(for: account))
        XCTAssertEqual(push.destination(for: "one"), account.context)
        XCTAssertEqual(
            try JSONDecoder().decode([String: String].self, from: Data(contentsOf: index)), [account.id: "one"])
        XCTAssertEqual(
            PushRequests.take(),
            ["GET /api/v1/instance", "POST /push/registrations", "PUT /api/v1/push/subscription"])
        await push.registered(Data([3, 4]))
        XCTAssertEqual(PushRequests.take(), ["PATCH /push/registrations/one"])
        XCTAssertEqual(try registry.registration(for: account)?.keys.auth, original.keys.auth)
        await push.refresh(enabled: false)
        XCTAssertEqual(PushRequests.take(), ["DELETE /api/v1/push/subscription", "DELETE /push/registrations/one"])
        XCTAssertNil(push.destination(for: "one"))
        XCTAssertTrue(try items.keys().isEmpty)
        XCTAssertTrue(try removals.keys().isEmpty)
        await push.refresh(enabled: true)
        let restored = try XCTUnwrap(registry.registration(for: account))
        XCTAssertNotEqual(restored.keys.p256dh, original.keys.p256dh)
        await manager.forgetAllForTesting()
        XCTAssertNil(push.destination(for: "one"))
        XCTAssertTrue(try items.keys().isEmpty)
    }
}

private final class PushRequests: URLProtocol, @unchecked Sendable {
    static let calls = Mutex([String]())

    static func take() -> [String] {
        calls.withLock { calls in
            defer { calls.removeAll() }
            return calls
        }
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        do {
            let url = try XCTUnwrap(request.url)
            let call = (request.httpMethod ?? "") + " " + url.path()
            Self.calls.withLock { $0.append(call) }
            let data: Data
            let status: Int
            switch call {
            case "GET /api/v1/instance":
                let file = URL(filePath: #filePath)
                    .deletingLastPathComponent().deletingLastPathComponent()
                    .deletingLastPathComponent().deletingLastPathComponent()
                    .appending(path: "shared/fixtures/instance/response.json")
                var json = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
                json["push_server_key"] = "test-vapid"
                data = try JSONSerialization.data(withJSONObject: json)
                status = 200
            case "POST /push/registrations":
                XCTAssertNil(request.value(forHTTPHeaderField: "Authorization"))
                data = Data(
                    #"{"id":"one","endpoint":"https://relay.invalid/push/send/one","secret":"test-relay"}"#.utf8)
                status = 201
            case "PUT /api/v1/push/subscription":
                XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test-access")
                data = Data(
                    """
                    {"id":"server","endpoint":"https://relay.invalid/push/send/one","server_key":"test-vapid",
                     "alerts":["mention","favourite","boost","follow"]}
                    """.utf8)
                status = 200
            case "PATCH /push/registrations/one", "DELETE /push/registrations/one":
                XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test-relay")
                data = Data()
                status = 204
            case "DELETE /api/v1/push/subscription":
                data = Data()
                status = 204
            default: throw URLError(.badURL)
            }
            let response = try XCTUnwrap(
                HTTPURLResponse(
                    url: url, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"]))
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            if !data.isEmpty { client?.urlProtocol(self, didLoad: data) }
            client?.urlProtocolDidFinishLoading(self)
        } catch {
            client?.urlProtocol(self, didFailWithError: error)
        }
    }
}

import CryptoKit
import Foundation
import Security

/// Signs a person of the local my's seed in without a browser, as the authorization page would, and approves the
/// consent: the tests get authorization codes and tokens of a real sign-in. The Keychain integration tests (hosted by
/// the app) and the UI-flow tests share this file.
///
/// my limits sign-ins and registrations per client IP and sign-ins per person, so every request of one test process
/// comes from one random client IP (`X-Forwarded-For`, which the local my trusts from this machine), the process
/// registers one client, and it signs each person in once and approves every further authorization with that session.
actor LocalMySignIn {
    static let shared = LocalMySignIn()

    /// An independent client changes a post while the app reads its Home stream.
    static func changePost(token: String, id: String? = nil, text: String? = nil, visibility: String = "unlisted")
        async throws -> String
    {
        var url = try origin().appending(path: "api/v1/statuses")
        if let id { url.append(path: id) }
        var request = URLRequest(url: url)
        request.httpMethod = id == nil ? "POST" : text == nil ? "DELETE" : "PUT"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(UUID().uuidString, forHTTPHeaderField: "Idempotency-Key")
        if let text {
            var body = ["text": text]
            if id == nil { body["visibility"] = visibility }
            request.httpBody = try JSONEncoder().encode(body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode
        let expected = id == nil ? 201 : text == nil ? 204 : 200
        guard status == expected else {
            throw Failure("Changing a test post returned \(status ?? 0), expected \(expected)")
        }
        if let id { return id }
        struct Created: Decodable { let id: String }
        return try JSONDecoder().decode(Created.self, from: data).id
    }

    /// Perform an interaction as a second user, independently of the running app.
    static func interact(token: String, path: String, remove: Bool = false) async throws {
        var request = URLRequest(url: try origin().appending(path: "api/v1/" + path))
        request.httpMethod = remove ? "DELETE" : "POST"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(UUID().uuidString, forHTTPHeaderField: "Idempotency-Key")
        let (_, response) = try await session.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw Failure("The demo server refused \(path)")
        }
    }

    /// The client IP of every request of this process.
    static let clientIP = "10.\(UInt8.random(in: 0...255)).\(UInt8.random(in: 0...255)).\(UInt8.random(in: 1...254))"
    /// The redirect URI of the client this process registers; nothing listens there, the tests read the redirect.
    static let redirectURI = URL(string: "http://127.0.0.1/callback")!
    static let scope = "read write follow push"

    /// The configuration of a session whose requests come from `clientIP`, for the clients under test.
    static func configuration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpAdditionalHeaders = ["X-Forwarded-For": clientIP]
        return configuration
    }

    /// A session whose requests come from `clientIP`, for the clients under test.
    static let session = URLSession(configuration: configuration())

    /// The tokens of one authorization.
    struct Tokens: Sendable {
        let accessToken: String
        let refreshToken: String
        let clientID: String
    }

    struct Failure: LocalizedError {
        let errorDescription: String?
        init(_ description: String) { errorDescription = description }
    }

    /// The origin of the local my, from MY_URL.
    static func origin() throws -> URL {
        guard let value = ProcessInfo.processInfo.environment["MY_URL"], let url = URL(string: value) else {
            throw Failure(
                "MY_URL is not set: run these tests with task ios:test or ios:test-flow, which start a local my")
        }
        return url
    }

    /// A session that does not follow redirects and keeps no cookies: my's cookies are `__Host-` cookies, which a
    /// cookie store does not send over http, so this type keeps and sends them itself.
    private let raw: URLSession = {
        let configuration = LocalMySignIn.configuration()
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpShouldSetCookies = false
        return URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
    }()

    private var registered: String?
    /// The cookies of each person, by name.
    private var cookies: [String: [String: String]] = [:]
    /// The people this process signed in.
    private var signedIn: Set<String> = []

    /// The client this process registered, registered on first use.
    func clientID() async throws -> String {
        if let registered { return registered }
        let origin = try Self.origin()
        var request = URLRequest(url: origin.appending(path: "oauth/register"))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "client_name": "mycroblog iOS tests",
            "redirect_uris": [Self.redirectURI.absoluteString],
            "scope": Self.scope,
        ])
        let (data, response) = try await raw.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 201 || (response as? HTTPURLResponse)?.statusCode == 200,
            let object = try JSONSerialization.jsonObject(with: data) as? [String: Any],
            let id = object["client_id"] as? String
        else {
            throw Failure("my did not register a client: \(String(decoding: data, as: UTF8.self))")
        }
        registered = id
        return id
    }

    /// Signs `person` in when this process has not yet, approves the authorization at `url` as that person, and
    /// returns the redirect to the client: `redirect_uri?code=…&state=…&iss=…`.
    func callback(approving url: URL, as person: String) async throws -> URL {
        var next = url
        for _ in 0..<6 {
            let (data, response) = try await send(get: next, as: person)
            if let location = response.value(forHTTPHeaderField: "Location") {
                let target = try resolve(location, against: next)
                if target.path() == Self.redirectURI.path() && target.host() == Self.redirectURI.host() {
                    return target
                }
                next = target
                continue
            }
            let screen = try Self.screen(in: data)
            switch screen["screen"] as? String {
            case "sign_in":
                next = try await signIn(person, screen: screen, at: next)
            case "authorize":
                return try await consent(screen, at: next, as: person)
            default:
                throw Failure("my showed the screen \(screen["screen"] ?? "none") at \(next): \(screen)")
            }
        }
        throw Failure("the authorization at \(url) did not reach the redirect URI")
    }

    /// The tokens of a new authorization of `person`, exchanged with PKCE as a client does.
    func tokens(of person: String) async throws -> Tokens {
        let origin = try Self.origin()
        let clientID = try await clientID()
        let verifier = Self.base64URL(Data((0..<32).map { _ in UInt8.random(in: 0...255) }))
        let challenge = Self.base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
        let state = UUID().uuidString
        var components = URLComponents(url: origin.appending(path: "oauth/authorize"), resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "redirect_uri", value: Self.redirectURI.absoluteString),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "scope", value: Self.scope),
            URLQueryItem(name: "state", value: state),
        ]
        let callback = try await callback(approving: components.url!, as: person)
        let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard let code = items.first(where: { $0.name == "code" })?.value,
            items.first(where: { $0.name == "state" })?.value == state
        else { throw Failure("the redirect \(callback) has no code of this authorization") }

        let object = try await form(
            post: origin.appending(path: "oauth/token"),
            [
                "grant_type": "authorization_code", "code": code, "redirect_uri": Self.redirectURI.absoluteString,
                "client_id": clientID, "code_verifier": verifier,
            ]
        )
        guard let access = object["access_token"] as? String, let refresh = object["refresh_token"] as? String else {
            throw Failure("my gave no tokens: \(object)")
        }
        return Tokens(accessToken: access, refreshToken: refresh, clientID: clientID)
    }

    /// Revokes `token` at my, as a client other than the one under test would.
    func revoke(_ token: String) async throws {
        _ = try await form(
            post: try Self.origin().appending(path: "oauth/revoke"),
            ["token": token, "client_id": try await clientID()]
        )
    }

    /// The HTTP status of `GET /api/v1/accounts/verify_credentials` with `accessToken`: 200 while it works.
    func verifyStatus(of accessToken: String, at origin: URL? = nil) async throws -> Int {
        let origin = try origin ?? Self.origin()
        var request = URLRequest(url: origin.appending(path: "api/v1/accounts/verify_credentials"))
        request.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        let (_, response) = try await raw.data(for: request)
        return (response as? HTTPURLResponse)?.statusCode ?? 0
    }

    // MARK: - The screens of my

    private func signIn(_ person: String, screen: [String: Any], at url: URL) async throws -> URL {
        guard !signedIn.contains(person) else {
            throw Failure("my asks \(person) to sign in again, which its limit of sign-ins per person would refuse")
        }
        signedIn.insert(person)
        let page = try resolve("/auth/sign_in", against: url)
        let response = try await post(
            page,
            [
                "csrf_token": screen["csrfToken"] as? String ?? "",
                "return_to": screen["returnTo"] as? String ?? "",
                "email": "\(person)@demo.test",
                "password": "demo-password-\(person)",
            ],
            as: person
        )
        guard let location = response.1.value(forHTTPHeaderField: "Location") else {
            throw Failure(
                "my did not sign \(person) in (\(response.1.statusCode)): \(String(decoding: response.0, as: UTF8.self).prefix(400))"
            )
        }
        return try resolve(location, against: page)
    }

    private func consent(_ screen: [String: Any], at url: URL, as person: String) async throws -> URL {
        guard let consent = screen["consent"] as? [String: Any] else {
            throw Failure("the authorize screen has no consent: \(screen)")
        }
        let fields: [String: String] = [
            "csrf_token": screen["csrfToken"] as? String ?? "",
            "client_id": consent["clientId"] as? String ?? "",
            "redirect_uri": consent["redirectUri"] as? String ?? "",
            "scope": consent["scope"] as? String ?? "",
            "state": consent["state"] as? String ?? "",
            "code_challenge": consent["codeChallenge"] as? String ?? "",
            "code_challenge_method": consent["codeChallengeMethod"] as? String ?? "",
            "response_type": consent["responseType"] as? String ?? "",
            "decision": "approve",
        ]
        let page = try resolve("/oauth/authorize", against: url)
        let (data, response) = try await post(page, fields, as: person)
        guard let location = response.value(forHTTPHeaderField: "Location") else {
            throw Failure(
                "my did not approve (\(response.statusCode)): \(String(decoding: data, as: UTF8.self).prefix(400))"
            )
        }
        return try resolve(location, against: page)
    }

    /// The data of an auth screen: `<script type="application/json" id="auth">{…}</script>`.
    private static func screen(in data: Data) throws -> [String: Any] {
        let html = String(decoding: data, as: UTF8.self)
        guard let start = html.range(of: #"<script type="application/json" id="auth">"#),
            let end = html.range(of: "</script>", range: start.upperBound..<html.endIndex),
            let object = try JSONSerialization.jsonObject(with: Data(html[start.upperBound..<end.lowerBound].utf8))
                as? [String: Any]
        else { throw Failure("the page has no auth data: \(html.prefix(400))") }
        return object
    }

    // MARK: - HTTP

    private func send(get url: URL, as person: String) async throws -> (Data, HTTPURLResponse) {
        var request = URLRequest(url: url)
        attach(cookiesOf: person, to: &request)
        return try await perform(request, as: person)
    }

    private func post(_ url: URL, _ fields: [String: String], as person: String) async throws -> (
        Data, HTTPURLResponse
    ) {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue(Self.origin(of: url), forHTTPHeaderField: "Origin")
        request.setValue("same-origin", forHTTPHeaderField: "Sec-Fetch-Site")
        request.httpBody = Data(Self.encode(fields).utf8)
        attach(cookiesOf: person, to: &request)
        return try await perform(request, as: person)
    }

    private func form(post url: URL, _ fields: [String: String]) async throws -> [String: Any] {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(Self.encode(fields).utf8)
        let (data, response) = try await raw.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw Failure("\(url.path()) answered \(status): \(String(decoding: data, as: UTF8.self))")
        }
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    private func perform(_ request: URLRequest, as person: String) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await raw.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw Failure("no HTTP answer to \(request)") }
        // Several Set-Cookie headers come joined by commas; a cookie starts with `name=`, a date's comma does not.
        let header = http.value(forHTTPHeaderField: "Set-Cookie") ?? ""
        for cookie in header.split(separator: /,\s*(?=[^;=\s]+=)/) {
            let pair = cookie.split(separator: ";", maxSplits: 1).first ?? ""
            let parts = pair.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
            guard parts.count == 2, !parts[0].isEmpty else { continue }
            cookies[person, default: [:]][parts[0]] = parts[1]
        }
        return (data, http)
    }

    private func attach(cookiesOf person: String, to request: inout URLRequest) {
        guard let jar = cookies[person], !jar.isEmpty else { return }
        request.setValue(jar.map { "\($0.key)=\($0.value)" }.joined(separator: "; "), forHTTPHeaderField: "Cookie")
    }

    private func resolve(_ location: String, against url: URL) throws -> URL {
        guard let target = URL(string: location, relativeTo: url)?.absoluteURL else {
            throw Failure("the redirect \(location) is not a URL")
        }
        return target
    }

    private static func origin(of url: URL) -> String {
        var origin = "\(url.scheme ?? "http")://\(url.host() ?? "")"
        if let port = url.port { origin += ":\(port)" }
        return origin
    }

    private static func encode(_ fields: [String: String]) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return fields.map { key, value in
            "\(key)=\(value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value)"
        }.joined(separator: "&")
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Hands each redirect to the caller instead of following it.
private final class NoRedirects: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        // The completion handler: the async form of this method crashes the compiler of Xcode 27.2 (Swift 6.4.2).
        completionHandler(nil)
    }
}

/// Whether this process may use the Keychain. A package's test process on the simulator has no entitlements and gets
/// errSecMissingEntitlement (-34018) for every item; the app's process, which hosts KeychainTests, has them.
enum TestKeychain {
    static let status: OSStatus = {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "dev.mycroblog.tests.keychain.\(UUID().uuidString)",
            kSecAttrAccount as String: "probe",
            kSecValueData as String: Data("probe".utf8),
        ]
        let status = SecItemAdd(query as CFDictionary, nil)
        SecItemDelete(query as CFDictionary)
        return status
    }()

    static var isAvailable: Bool { status == errSecSuccess }

    static var unavailable: String {
        "the Keychain refuses this test process (OSStatus \(status)): a package's tests on the simulator have no "
            + "entitlements; these tests need a test target hosted by the app"
    }

    /// Fails the test, rather than skipping it, where the Keychain refuses this process: in the test bundle hosted by
    /// the app it must work, and a skip would leave the check green with these tests covering nothing.
    static func require() throws {
        guard isAvailable else { throw Unavailable(description: unavailable) }
    }

    struct Unavailable: Error, CustomStringConvertible {
        let description: String
    }
}

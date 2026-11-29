// Signing in to a my server with OAuth (ADR-0004): the authorization code grant with PKCE (S256), the app's
// `client_id` document on the project's site, and a claimed https redirect. The endpoints are not part of the client
// API's document, so this file speaks RFC 6749, 7636, 7009, 8414 and 9207 itself.
import CryptoKit
import Foundation

/// Who the app is to the servers: its `client_id`, its redirect URI, and the scope it asks for. Tests pass a client
/// registered with the server's dynamic registration.
public struct OAuthConfiguration: Sendable, Hashable, Codable {
    /// The `client_id`: for the app, the URL of its client ID metadata document.
    public var clientID: String
    /// The redirect URI, a claimed https URL of the project's site.
    public var redirectURI: URL
    /// The scopes asked for, space-separated.
    public var scope: String

    public init(clientID: String, redirectURI: URL, scope: String = OAuthConfiguration.app.scope) {
        self.clientID = clientID
        self.redirectURI = redirectURI
        self.scope = scope
    }

    /// The app's own: the documents on mobile.mycroblog.dev (ADR-0004 §4).
    public static let app = OAuthConfiguration(
        clientID: "https://mobile.mycroblog.dev/oauth/client-metadata.json",
        redirectURI: URL(string: "https://mobile.mycroblog.dev/oauth/callback")!,
        scope: "read write follow push"
    )
}

/// The endpoints of a server's authorization server, from its metadata (RFC 8414).
public struct AuthorizationServer: Sendable, Hashable, Codable {
    /// The issuer, which the server's callback names in `iss` (RFC 9207).
    public var issuer: String
    public var authorizationEndpoint: URL
    public var tokenEndpoint: URL
    /// The revocation endpoint (RFC 7009), or nil when the server does not name one.
    public var revocationEndpoint: URL?

    public init(issuer: String, authorizationEndpoint: URL, tokenEndpoint: URL, revocationEndpoint: URL?) {
        self.issuer = issuer
        self.authorizationEndpoint = authorizationEndpoint
        self.tokenEndpoint = tokenEndpoint
        self.revocationEndpoint = revocationEndpoint
    }
}

/// A sign-in in progress: what was sent to the authorization endpoint, kept until its callback arrives.
public struct AuthorizationRequest: Sendable, Hashable, Codable {
    /// The origin of the server being signed in to.
    public var origin: URL
    public var server: AuthorizationServer
    public var configuration: OAuthConfiguration
    /// The URL to open in the browser.
    public var url: URL
    public var state: String
    public var codeVerifier: String
}

/// An access token and the refresh token that replaces it.
public struct TokenSet: Sendable, Hashable, Codable {
    public var accessToken: String
    public var refreshToken: String
    /// When the access token expires.
    public var expiresAt: Date
    /// The scopes granted, space-separated.
    public var scope: String?

    public init(accessToken: String, refreshToken: String, expiresAt: Date, scope: String? = nil) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.expiresAt = expiresAt
        self.scope = scope
    }
}

/// What the app keeps of a signed-in account in the Keychain: its tokens, and where to refresh and revoke them.
public struct Credential: Sendable, Hashable, Codable {
    public var server: AuthorizationServer
    public var configuration: OAuthConfiguration
    public var tokens: TokenSet

    public init(server: AuthorizationServer, configuration: OAuthConfiguration, tokens: TokenSet) {
        self.server = server
        self.configuration = configuration
        self.tokens = tokens
    }
}

/// Why signing in, refreshing or revoking failed.
public enum OAuthError: Error, Sendable, Hashable {
    /// The server did not answer.
    case unreachable
    /// The server does not sign in apps as this app does: no metadata, no `client_id` documents, or no S256.
    case unsupportedServer
    /// The user declined on the consent screen (`access_denied`).
    case denied
    /// The callback is not the answer to this request: another `state`, or an `iss` that is not the server's.
    case mismatchedCallback
    /// The refresh token or the code expired or was revoked (`invalid_grant`): the account has to sign in again.
    case invalidGrant
    /// The rate limit was reached; trying again is allowed after `retryAfter` seconds, when the server says.
    case rateLimited(retryAfter: Int?)
    /// The server answered with another OAuth error.
    case server(error: String, description: String?)
    /// The server answered with something that is not an OAuth answer.
    case invalidAnswer
}

/// The OAuth client of the app, over `session`.
public struct OAuthClient: Sendable {
    public let configuration: OAuthConfiguration
    private let session: URLSession

    public init(configuration: OAuthConfiguration = .app, session: URLSession = .shared) {
        self.configuration = configuration
        self.session = session
    }

    /// The authorization server of the server at `origin`, from `/.well-known/oauth-authorization-server`.
    public func authorizationServer(at origin: URL) async throws(OAuthError) -> AuthorizationServer {
        let url = origin.appending(path: ".well-known/oauth-authorization-server")
        let (data, status) = try await send(URLRequest(url: url))
        guard status == 200 else { throw status == 404 ? .unsupportedServer : Self.error(status: status, data) }
        struct Metadata: Decodable {
            var issuer: String
            var authorizationEndpoint: URL
            var tokenEndpoint: URL
            var revocationEndpoint: URL?
            var codeChallengeMethodsSupported: [String]?
            var clientIdMetadataDocumentSupported: Bool?
        }
        guard let metadata = try? Self.snakeCase.decode(Metadata.self, from: data) else { throw .unsupportedServer }
        guard metadata.codeChallengeMethodsSupported?.contains("S256") ?? false,
            URL(string: metadata.issuer).map(Self.origin(of:)) == Self.origin(of: origin)
        else { throw .unsupportedServer }
        if configuration.clientID.hasPrefix("https://"), metadata.clientIdMetadataDocumentSupported != true {
            throw .unsupportedServer
        }
        return AuthorizationServer(
            issuer: metadata.issuer,
            authorizationEndpoint: metadata.authorizationEndpoint,
            tokenEndpoint: metadata.tokenEndpoint,
            revocationEndpoint: metadata.revocationEndpoint
        )
    }

    /// A new sign-in to the server at `origin`: its authorization URL with a fresh `state` and PKCE verifier.
    public func authorizationRequest(at origin: URL) async throws(OAuthError) -> AuthorizationRequest {
        let server = try await authorizationServer(at: origin)
        let verifier = Self.randomString()
        let state = Self.randomString()
        let challenge = Self.base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
        guard var components = URLComponents(url: server.authorizationEndpoint, resolvingAgainstBaseURL: false)
        else { throw .invalidAnswer }
        let existing = components.queryItems ?? []
        components.queryItems =
            existing + [
                URLQueryItem(name: "response_type", value: "code"),
                URLQueryItem(name: "client_id", value: configuration.clientID),
                URLQueryItem(name: "redirect_uri", value: configuration.redirectURI.absoluteString),
                URLQueryItem(name: "scope", value: configuration.scope),
                URLQueryItem(name: "state", value: state),
                URLQueryItem(name: "code_challenge", value: challenge),
                URLQueryItem(name: "code_challenge_method", value: "S256"),
            ]
        // A "+" in a query item would read as a space.
        let query = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        components.percentEncodedQuery = query
        guard let url = components.url else { throw .invalidAnswer }
        return AuthorizationRequest(
            origin: origin, server: server, configuration: configuration, url: url, state: state,
            codeVerifier: verifier)
    }

    /// Whether `url` is a callback of this client's redirect URI.
    public func isCallback(_ url: URL) -> Bool {
        Self.isCallback(url, of: configuration.redirectURI)
    }

    static func isCallback(_ url: URL, of redirectURI: URL) -> Bool {
        url.scheme == redirectURI.scheme && url.host() == redirectURI.host() && url.path() == redirectURI.path()
    }

    /// The code of the callback `url` of `request`, once its `state` and `iss` are checked.
    public static func code(from url: URL, of request: AuthorizationRequest) throws(OAuthError) -> String {
        guard isCallback(url, of: request.configuration.redirectURI),
            let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        else { throw .mismatchedCallback }
        func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
        guard value("state") == request.state else { throw .mismatchedCallback }
        // RFC 9207: an authorization response names its issuer; one that names another is not this server's.
        if let issuer = value("iss"), issuer != request.server.issuer { throw .mismatchedCallback }
        if let error = value("error") {
            throw error == "access_denied" ? .denied : .server(error: error, description: value("error_description"))
        }
        guard value("iss") != nil, let code = value("code"), !code.isEmpty else { throw .mismatchedCallback }
        return code
    }

    /// Exchanges the code of the callback `url` of `request` for tokens.
    public func exchange(callback url: URL, of request: AuthorizationRequest) async throws(OAuthError) -> Credential {
        let code = try Self.code(from: url, of: request)
        let tokens = try await tokenRequest(
            at: request.server.tokenEndpoint,
            form: [
                ("grant_type", "authorization_code"),
                ("code", code),
                ("redirect_uri", request.configuration.redirectURI.absoluteString),
                ("client_id", request.configuration.clientID),
                ("code_verifier", request.codeVerifier),
            ])
        return Credential(server: request.server, configuration: request.configuration, tokens: tokens)
    }

    /// New tokens for the refresh token of `credential`, which stops working (my rotates it on every use).
    public func refresh(_ credential: Credential) async throws(OAuthError) -> Credential {
        let tokens = try await tokenRequest(
            at: credential.server.tokenEndpoint,
            form: [
                ("grant_type", "refresh_token"),
                ("refresh_token", credential.tokens.refreshToken),
                ("client_id", credential.configuration.clientID),
            ])
        return Credential(server: credential.server, configuration: credential.configuration, tokens: tokens)
    }

    /// Revokes the refresh token of `credential` and its whole family at the server (RFC 7009).
    public func revoke(_ credential: Credential) async throws(OAuthError) {
        guard let endpoint = credential.server.revocationEndpoint else { return }
        let (data, status) = try await send(
            Self.formRequest(
                to: endpoint,
                form: [
                    ("token", credential.tokens.refreshToken),
                    ("token_type_hint", "refresh_token"),
                    ("client_id", credential.configuration.clientID),
                ]))
        guard status == 200 else { throw Self.error(status: status, data) }
    }

    private func tokenRequest(at endpoint: URL, form: [(String, String)]) async throws(OAuthError) -> TokenSet {
        let sentAt = Date.now
        let (data, status) = try await send(Self.formRequest(to: endpoint, form: form))
        guard status == 200 else { throw Self.error(status: status, data) }
        struct Answer: Decodable {
            var accessToken: String
            var refreshToken: String
            var tokenType: String
            var expiresIn: Double
            var scope: String?
        }
        guard let answer = try? Self.snakeCase.decode(Answer.self, from: data),
            answer.tokenType.lowercased() == "bearer"
        else { throw .invalidAnswer }
        return TokenSet(
            accessToken: answer.accessToken,
            refreshToken: answer.refreshToken,
            expiresAt: sentAt.addingTimeInterval(answer.expiresIn),
            scope: answer.scope
        )
    }

    private func send(_ request: URLRequest) async throws(OAuthError) -> (Data, Int) {
        var request = request
        request.timeoutInterval = Self.timeout
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw OAuthError.invalidAnswer }
            if http.statusCode == 429 {
                throw OAuthError.rateLimited(
                    retryAfter: http.value(forHTTPHeaderField: "Retry-After").flatMap { Int($0) })
            }
            return (data, http.statusCode)
        } catch let error as OAuthError {
            throw error
        } catch {
            throw .unreachable
        }
    }

    /// How long a request to the authorization server may take; a refresh lease outlives it (ADR-0007 §4).
    public static let timeout: TimeInterval = 30

    private static func formRequest(to url: URL, form: [(String, String)]) -> URLRequest {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        let body = form.map { name, value in
            let encoded = value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
            return name + "=" + encoded
        }.joined(separator: "&")
        request.httpBody = Data(body.utf8)
        return request
    }

    /// Reads the snake_case members of OAuth's JSON into camelCase properties.
    private static var snakeCase: JSONDecoder {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return decoder
    }

    private static func error(status: Int, _ data: Data) -> OAuthError {
        struct Answer: Decodable {
            var error: String
            var errorDescription: String?
        }
        guard let answer = try? Self.snakeCase.decode(Answer.self, from: data) else { return .invalidAnswer }
        if answer.error == "invalid_grant" { return .invalidGrant }
        return .server(error: answer.error, description: answer.errorDescription)
    }

    private static func origin(of url: URL) -> String {
        var components = URLComponents()
        components.scheme = url.scheme?.lowercased()
        components.host = url.host()?.lowercased()
        components.port = url.port
        return components.string ?? url.absoluteString
    }

    private static func randomString() -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        for index in bytes.indices { bytes[index] = UInt8.random(in: .min ... .max) }
        return base64URL(Data(bytes))
    }

    private static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

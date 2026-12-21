// The client of the API of `my`. Its operations and types are generated into the target GeneratedAPI (ADR-0003 §2)
// and stay inside this package; what the rest of the app uses is written here.
import Foundation
import GeneratedAPI
import OpenAPIRuntime
import OpenAPIURLSession

/// A connection to the client API of one `my` server.
public struct APIClient: Sendable {
    /// The generated client, for the operations this package wraps.
    package let generated: Client
    /// Event streams read bytes as they arrive on the same session as the buffered operations.
    let session: URLSession
    let tokens: (any AccessTokenProvider)?
    /// The origin of the server.
    public let origin: URL

    /// A client of the server at `origin` (such as `https://example.social`), over `session`; with `tokens`, its
    /// requests are those of the signed-in account whose access token it gives.
    ///
    /// The generated client buffers bodies: the operations read every answer whole, and the streaming mode of
    /// URLSessionTransport 1.4.0, which suspends the task above 32 KiB of unread body, at times leaves an answer my sent
    /// unfinished until the request times out.
    public init(origin: URL, session: URLSession = .shared, tokens: (any AccessTokenProvider)? = nil) {
        self.init(
            origin: origin,
            transport: URLSessionTransport(configuration: .init(session: session, httpBodyProcessingMode: .buffered)),
            middlewares: tokens.map { [AuthenticationMiddleware(tokens: $0)] } ?? [],
            session: session, tokens: tokens
        )
    }

    /// A client of the server at `origin` over `transport`, such as a stub in a test.
    package init(
        origin: URL, transport: any ClientTransport, middlewares: [any ClientMiddleware] = [],
        session: URLSession = .shared, tokens: (any AccessTokenProvider)? = nil
    ) {
        self.session = session
        self.tokens = tokens
        self.origin = origin
        generated = Client(
            serverURL: Self.baseURL(of: origin),
            configuration: Configuration(dateTranscoder: RFC3339DateTranscoder()),
            transport: transport,
            middlewares: middlewares + [DraftVersionMiddleware(), NavigationPlaceMiddleware()]
        )
    }

    /// The URL the operations' paths are relative to: the document's server, `/api/v1`, on `origin`.
    package static func baseURL(of origin: URL) -> URL {
        origin.appending(path: "api/v1")
    }
}

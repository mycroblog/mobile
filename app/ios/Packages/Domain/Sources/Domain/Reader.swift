// The context the store keys its records by (ADR-0007 §3, ADR-0008 §2): a reader who has not signed in, keyed by the
// server's origin, or a signed-in account, keyed by the server's origin and the account's ID.
import Foundation

/// The context of the records of one reader: the server they read, and the account they signed in with, if any.
public struct ReaderContext: Sendable, Hashable, Codable {
    /// The origin of the server, such as `https://example.social`.
    public var origin: URL
    /// The ID of the signed-in account on the server, or nil for a reader who has not signed in.
    public var accountID: String?

    public init(origin: URL, accountID: String? = nil) {
        self.origin = origin
        self.accountID = accountID
    }

    public init(server: ServerAddress) {
        self.init(origin: server.origin)
    }

    /// Whether the context is a signed-in account's.
    public var isSignedIn: Bool { accountID != nil }

    /// The key of the context in the store.
    public var key: String {
        if let accountID {
            "account:" + accountID + "@" + origin.absoluteString
        } else {
            "reader:" + origin.absoluteString
        }
    }

    /// The host of the server as a screen shows it, with the port when it is not the scheme's default, so that two
    /// servers on one host stay apart: `example.social`, `my.localhost:8791`.
    public var host: String {
        guard let host = origin.host() else { return origin.absoluteString }
        let defaultPort = origin.scheme?.lowercased() == "http" ? 80 : 443
        guard let port = origin.port, port != defaultPort else { return host }
        return host + ":" + String(port)
    }
}

/// Why reading a timeline or a post's thread failed, as the screen tells it apart.
public enum TimelineLoadError: Error, Sendable, Hashable {
    /// The server did not answer.
    case unreachable
    /// The server does not offer the timeline (404): its destination is hidden. For a post: it is gone, or the reader
    /// may not see it.
    case notFound
    /// The rate limit was reached (429); trying again is allowed after `retryAfter` seconds, when the server says.
    case rateLimited(retryAfter: Int?)
    /// The server answered with another problem; `title` is its summary, localized from `Accept-Language`.
    case problem(title: String, status: Int)
    /// The server answered with something that is not a timeline, or not a post.
    case invalidAnswer
}

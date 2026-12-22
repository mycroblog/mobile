import Foundation

/// Reads what a server says about itself. The screens use it; a test passes a stub.
public protocol InstanceLookup: Sendable {
    /// The instance of the server at `address`.
    ///
    /// - Throws: An `InstanceLookupError`, or `CancellationError` when the task was cancelled.
    func instance(at address: ServerAddress) async throws -> Instance
}

/// The server a reader reads without an account, and the public timelines it was last known to offer.
public struct ChosenServer: Sendable, Hashable, Codable {
    public var context: ReaderContext
    /// The public timelines it offers to a reader who has not signed in, as its instance last said.
    public var publicTimelines: [PublicTimeline]
    public var navigation: ServerNavigation?

    public init(context: ReaderContext, publicTimelines: [PublicTimeline], navigation: ServerNavigation? = nil) {
        self.context = context
        self.publicTimelines = publicTimelines
        self.navigation = navigation
    }
}

/// The choice of a server to read without an account, kept across launches.
public protocol ServerSelection: Sendable {
    func load() -> ChosenServer?
    func save(_ server: ChosenServer?)
}

/// A sign-in that waits for the browser: the URL to open, and the callback that ends it.
public struct SignInRequest: Sendable, Hashable {
    /// The authorization page of the server.
    public var url: URL
    /// The host and the path of the claimed https redirect.
    public var callbackHost: String
    public var callbackPath: String

    public init(url: URL, callbackHost: String, callbackPath: String) {
        self.url = url
        self.callbackHost = callbackHost
        self.callbackPath = callbackPath
    }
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
    /// The server signed the account in, but its profile could not be read. ``ReaderAccounts/retrySignIn()`` reads it
    /// again without the browser.
    case accountNotRead
    /// The account could not be kept on this device. ``ReaderAccounts/retrySignIn()`` tries again.
    case notSaved

    /// Whether the sign-in can go on from where it failed, without the browser.
    public var canRetry: Bool { self == .accountNotRead || self == .notSaved }
}

/// Account operations available to the session. Credentials stay inside the implementation.
public protocol ReaderAccounts: Sendable {
    associatedtype Sync: ReaderSync
    func accounts() -> [SignedInAccount]
    func updates() -> AsyncStream<[SignedInAccount]>
    func sync(of account: SignedInAccount) -> Sync?
    func beginSignIn(to origin: URL) async throws(SignInError) -> SignInRequest
    func isSignInCallback(_ url: URL) -> Bool
    func finishSignIn(callback: URL) async throws(SignInError) -> SignedInAccount
    /// Goes on with the sign-in that failed after the server had accepted it (``SignInError/canRetry``).
    func retrySignIn() async throws(SignInError) -> SignedInAccount
    /// Gives up the sign-in that ``retrySignIn()`` would go on with, and revokes its tokens.
    func abandonSignIn() async
    /// Throws, and leaves the account as it was, when it cannot be removed from this device.
    func signOut(_ account: SignedInAccount) async throws
    func sendPendingRevocations() async
    func refreshAccounts() async
}

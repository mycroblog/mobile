// A signed-in account as the app and its extensions know it, without its secrets: the account context of
// ADR-0007 §5. The tokens are in the Keychain, apart from it.
import Foundation

/// An account signed in to a server: who it is, where, and what its server offers it.
public struct SignedInAccount: Sendable, Hashable, Codable, Identifiable {
    /// The origin of the server, such as `https://example.social`.
    public var origin: URL
    /// The ID of the account on its server.
    public var accountID: String
    /// The username on its server, such as `alice`.
    public var username: String
    /// The display name, or the username when it has none.
    public var displayName: String
    /// The small avatar, or nil when the account has none.
    public var avatar: URL?
    /// The server-provided timelines its server offers it, as its instance last said.
    public var publicTimelines: [PublicTimeline]
    public var followsNobody: Bool?
    public var remoteFollowing: Bool?
    public var articlePermission: Bool?
    /// Whether the account may create events, and start voice rooms; nil while its server has not said.
    public var createsEvents: Bool?
    public var startsVoiceRooms: Bool?
    public var permittedVisibilities: [PostVisibility]?
    public var postingDefaults: PostingDefaults?
    public var navigation: ServerNavigation?
    /// Whether its refresh token expired or was revoked: it has to sign in again, and its notifications stopped
    /// (ADR-0007 §4).
    public var needsSignIn: Bool

    public init(
        origin: URL,
        accountID: String,
        username: String,
        displayName: String,
        avatar: URL? = nil,
        publicTimelines: [PublicTimeline] = [],
        needsSignIn: Bool = false
    ) {
        self.origin = origin
        self.accountID = accountID
        self.username = username
        self.displayName = displayName
        self.avatar = avatar
        self.publicTimelines = publicTimelines
        self.needsSignIn = needsSignIn
    }

    /// Applies who creates events and voice rooms on its server: everyone, or the accounts permitted to.
    public mutating func applyRestrictions(of instance: Instance) {
        if !instance.restrictedEvents { createsEvents = true }
        if !instance.restrictedVoiceRooms { startsVoiceRooms = true }
    }

    /// The account's key: its context's key, unique across servers.
    public var id: String { context.key }

    /// The context the store keys the account's records by.
    public var context: ReaderContext { ReaderContext(origin: origin, accountID: accountID) }

    /// The host of its server, such as `example.social`, with the port when it is not the scheme's default.
    public var host: String { context.host }

    /// The account's address, such as `@alice@example.social`, or `@alice@my.localhost:8791` on a server at a port
    /// that is not the scheme's default.
    public var address: String { "@" + username + "@" + host }
}

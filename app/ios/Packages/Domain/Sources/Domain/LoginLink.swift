import Foundation

/// An invitation to open the server's sign-in page. It contains no trusted account identity.
public struct LoginLink: Hashable, Sendable {
    public let address: ServerAddress
    public let username: String?

    /// Match the wire spelling before Foundation can normalize escapes, user info or empty URL components.
    public init?(parsing text: String) {
        let prefix = "mycroblog://"
        guard text.hasPrefix(prefix), text.utf8.allSatisfy({ $0 < 128 }),
            let match = text.dropFirst(prefix.count).wholeMatch(
                of: #/(?:([A-Za-z0-9_]{1,30})@)?([A-Za-z0-9.-]{1,253})(?::([1-9][0-9]{0,4}))?/(?:login|logion)/#)
        else { return nil }
        let host = match.2.lowercased()
        if host != "localhost" {
            let labels = host.split(separator: ".", omittingEmptySubsequences: false)
            guard labels.count >= 2, labels.last?.first?.isLetter == true,
                labels.allSatisfy({ (1...63).contains($0.count) && $0.first != "-" && $0.last != "-" })
            else { return nil }
        }
        let port = match.3.map { ":" + $0 } ?? ""
        let origin = "https://" + host + port
        guard let address = ServerAddress(parsing: origin), address.origin.absoluteString == origin else { return nil }
        self.address = address
        username = match.1.map(String.init)
    }

    /// A link can suggest switching to a session, never restore or create one.
    public func signedInAccount(in accounts: [SignedInAccount]) -> SignedInAccount? {
        guard let username else { return nil }
        let matches = accounts.filter { !$0.needsSignIn && $0.origin == address.origin && $0.username == username }
        return matches.count == 1 ? matches.first : nil
    }
}

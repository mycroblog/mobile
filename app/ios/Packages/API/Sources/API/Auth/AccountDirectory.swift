// The record of the signed-in accounts in the shared container (ADR-0007 §5): who they are, without their secrets.
// Only the app writes it, replacing the file at once; the extensions only read it.
import Domain
import Foundation

/// The signed-in accounts, in the order they were added, in a file at `url`.
public struct AccountDirectory: Sendable {
    public let url: URL

    public init(url: URL = SharedContainer.directory().appending(path: "Accounts/accounts.json")) {
        self.url = url
    }

    /// The accounts now; none when the file is missing or cannot be read.
    public func load() -> [SignedInAccount] {
        guard let data = try? Data(contentsOf: url) else { return [] }
        return (try? JSONDecoder().decode([SignedInAccount].self, from: data)) ?? []
    }

    /// Replaces the accounts with `accounts`.
    public func save(_ accounts: [SignedInAccount]) throws {
        try FileManager.default.createDirectory(
            at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        try encoder.encode(accounts).write(
            to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

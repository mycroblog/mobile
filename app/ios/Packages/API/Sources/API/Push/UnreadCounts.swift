import CryptoKit
import Domain
import Foundation

/// How many notifications of each account wait to be read, for the number on the app icon. The app and the notification
/// service extension both write here, possibly at once, so each account has a file of its own, replaced as a whole.
public struct UnreadCounts: Sendable {
    private struct Entry: Codable {
        var count: Int
        /// The notification that was counted last without asking the server: a message sent again counts once.
        var added: String?
    }

    private let directory: URL

    public init(directory: URL = SharedContainer.directory().appending(path: "Accounts/Unread")) {
        self.directory = directory
    }

    /// The count as the server gave it.
    public func save(_ count: Int, of account: SignedInAccount) throws {
        try write(Entry(count: max(0, count)), of: account)
    }

    /// Counts the notification `id` on top of the last count. Without one there is nothing to add to.
    public func add(_ id: String, of account: SignedInAccount) throws {
        guard let entry = entry(of: account), entry.added != id else { return }
        try write(Entry(count: entry.count + 1, added: id), of: account)
    }

    /// The unread notifications of `account`, or nil when they were never counted.
    public func count(of account: SignedInAccount) -> Int? { entry(of: account)?.count }

    /// The unread notifications of `accounts` together, or nil when none of them was ever counted.
    public func total(of accounts: [SignedInAccount]) -> Int? {
        let counts = accounts.filter { !$0.needsSignIn }.compactMap { entry(of: $0)?.count }
        return counts.isEmpty ? nil : counts.reduce(0, +)
    }

    /// Forgets every account that is not one of `accounts`.
    public func prune(keeping accounts: [SignedInAccount]) {
        let kept = Set(accounts.map { file(of: $0).lastPathComponent })
        let files = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        for file in files ?? [] where file.pathExtension == "json" && !kept.contains(file.lastPathComponent) {
            try? FileManager.default.removeItem(at: file)
        }
    }

    private func file(of account: SignedInAccount) -> URL {
        let digest = SHA256.hash(data: Data(account.id.utf8))
        return directory.appending(path: digest.map { String(format: "%02x", $0) }.joined() + ".json")
    }

    private func entry(of account: SignedInAccount) -> Entry? {
        (try? Data(contentsOf: file(of: account))).flatMap { try? JSONDecoder().decode(Entry.self, from: $0) }
    }

    private func write(_ entry: Entry, of account: SignedInAccount) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try JSONEncoder().encode(entry).write(
            to: file(of: account), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
}

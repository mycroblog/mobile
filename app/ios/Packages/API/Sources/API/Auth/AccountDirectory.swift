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

    /// The accounts now; none when the file is missing or cannot be read. An entry that cannot be read is left out.
    public func load() -> [SignedInAccount] {
        (try? read())?.accounts ?? []
    }

    /// Applies `body` to the accounts, saves them and returns them. A file that the system refuses to read stays as it
    /// is, and this throws; what is read but not understood moves to a file next to it before the save. The caller
    /// makes one change at a time.
    public func change(_ body: (inout [SignedInAccount]) -> Void) throws -> [SignedInAccount] {
        let (current, unreadable) = try read()
        var accounts = current
        body(&accounts)
        guard accounts != current else { return accounts }
        if let unreadable, !unreadable.isEmpty {
            let name = "accounts.unreadable-\(UUID().uuidString).json"
            try unreadable.write(
                to: url.deletingLastPathComponent().appending(path: name),
                options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
        try save(accounts)
        return accounts
    }

    /// The accounts of the file, and the JSON of what is not one: the whole file, or its entries that are not accounts.
    private func read() throws -> (accounts: [SignedInAccount], unreadable: Data?) {
        let data: Data
        do {
            data = try Data(contentsOf: url)
        } catch {
            if !FileManager.default.fileExists(atPath: url.path(percentEncoded: false)) { return ([], nil) }
            throw error
        }
        let decoder = JSONDecoder()
        if let accounts = try? decoder.decode([SignedInAccount].self, from: data) { return (accounts, nil) }
        guard let entries = (try? JSONSerialization.jsonObject(with: data)) as? [Any] else { return ([], data) }
        var accounts: [SignedInAccount] = []
        var rest: [Any] = []
        for entry in entries {
            if let object = entry as? [String: Any], let json = try? JSONSerialization.data(withJSONObject: object),
                let account = try? decoder.decode(SignedInAccount.self, from: json)
            {
                accounts.append(account)
            } else {
                rest.append(entry)
            }
        }
        return (accounts, try JSONSerialization.data(withJSONObject: rest))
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

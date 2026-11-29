// The lease of ADR-0007 §4 that keeps one token refresh at a time across the app and its extensions: an "in progress"
// record (its owner and its expiry) in the shared container. A file lock is held only for the instant of reading or
// writing the record, never across the request, so that no process is suspended holding it (0xDEAD10CC).
import CryptoKit
import Darwin
import Foundation

/// The container the app shares with its extensions.
public enum SharedContainer {
    /// The App Group's container, or, in a build without the App Group (a test bundle, an unsigned build), the
    /// process's Application Support directory, which no other process shares.
    public static func directory(appGroup: String = CredentialStore.appGroup) -> URL {
        if let url = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup) {
            return url
        }
        return URL.applicationSupportDirectory.appending(path: "Shared")
    }
}

/// A refresh in progress for one account.
public struct Lease: Sendable, Hashable, Codable {
    /// Who holds it: a process and a refresh of it.
    public var owner: String
    /// When it stops holding, whether or not its owner gave it back.
    public var expiresAt: Date
}

/// The refresh leases of the accounts, one file per account in `directory`.
public struct RefreshLease: Sendable {
    /// How long a lease holds: longer than a refresh request may take (ADR-0007 §4).
    public static let duration: TimeInterval = OAuthClient.timeout * 3

    public let directory: URL

    public init(directory: URL = SharedContainer.directory().appending(path: "Leases")) {
        self.directory = directory
    }

    /// Takes the lease of `key` for `owner` until `duration` from now, unless another owner holds one that has not
    /// expired; returns whether it did.
    public func acquire(_ key: String, owner: String, duration: TimeInterval = RefreshLease.duration) -> Bool {
        withLock(key) { url in
            if let lease = Self.read(url), lease.owner != owner, lease.expiresAt > .now { return false }
            let lease = Lease(owner: owner, expiresAt: .now.addingTimeInterval(duration))
            guard let data = try? JSONEncoder().encode(lease) else { return false }
            return (try? data.write(to: url, options: .atomic)) != nil
        } ?? false
    }

    /// Gives back the lease of `key`, when `owner` holds it.
    public func release(_ key: String, owner: String) {
        _ = withLock(key) { url in
            if Self.read(url)?.owner == owner { try? FileManager.default.removeItem(at: url) }
        }
    }

    /// The lease of `key` that holds now, or nil when none does.
    public func current(_ key: String) -> Lease? {
        withLock(key) { url in Self.read(url).flatMap { $0.expiresAt > .now ? $0 : nil } } ?? nil
    }

    private static func read(_ url: URL) -> Lease? {
        (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(Lease.self, from: $0) }
    }

    /// Runs `body` with the record's URL while holding the lock file of `key`, or returns nil when it cannot be taken.
    private func withLock<T>(_ key: String, _ body: (URL) -> T) -> T? {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let name = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        let lockPath = directory.appending(path: name + ".lock").path(percentEncoded: false)
        let descriptor = open(lockPath, O_RDWR | O_CREAT | O_CLOEXEC, 0o600)
        guard descriptor >= 0 else { return nil }
        defer { close(descriptor) }
        guard flock(descriptor, LOCK_EX) == 0 else { return nil }
        defer { flock(descriptor, LOCK_UN) }
        return body(directory.appending(path: name + ".lease"))
    }
}

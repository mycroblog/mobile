// How the screens follow the store: a burst of writes reaches them as its last state, and a record that did not change
// is decoded once.
import Domain
import Foundation
import GRDB
import Synchronization

extension TimelineStore {
    /// How long a list rests after a change was published. What is written meanwhile comes as one.
    static let rest = Duration.milliseconds(100)

    /// What `fetch` reads now and after every change, without the values that another one followed before they could be
    /// shown. A single change comes at once.
    func publish<Value: Equatable & Sendable>(
        _ fetch: @escaping @Sendable (Database) throws -> Value
    ) -> AsyncThrowingStream<Value, any Error> {
        let writer = writer
        return AsyncThrowingStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            let task = Task {
                let observation = ValueObservation.tracking(fetch).removeDuplicates()
                do {
                    for try await value in observation.values(in: writer, bufferingPolicy: .bufferingNewest(1)) {
                        continuation.yield(value)
                        try await Task.sleep(for: Self.rest)
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

/// The posts and accounts that one observation read last. A record whose bytes are the same is not decoded again, and
/// its value is the same one, so that comparing two lists costs little where nothing changed.
final class DecodedRecords: Sendable {
    private struct Records {
        var posts: [String: (data: Data, value: Post)] = [:]
        var accounts: [String: (data: Data, value: Account)] = [:]
        var decoded = 0
    }

    private let records = Mutex(Records())

    /// How many records were decoded until now.
    var decoded: Int { records.withLock { $0.decoded } }

    func post(_ id: String, from data: Data, with decoder: JSONDecoder) throws -> Post {
        try records.withLock { records in
            if let known = records.posts[id], known.data == data { return known.value }
            let value = try decoder.decode(Post.self, from: data)
            records.posts[id] = (data, value)
            records.decoded += 1
            return value
        }
    }

    func account(_ id: String, from data: Data, with decoder: JSONDecoder) throws -> Account {
        try records.withLock { records in
            if let known = records.accounts[id], known.data == data { return known.value }
            let value = try decoder.decode(Account.self, from: data)
            records.accounts[id] = (data, value)
            records.decoded += 1
            return value
        }
    }

    /// Forgets what the list no longer has.
    func keep(posts: Set<String>, accounts: Set<String>) {
        records.withLock { records in
            if records.posts.count > posts.count { records.posts = records.posts.filter { posts.contains($0.key) } }
            if records.accounts.count > accounts.count {
                records.accounts = records.accounts.filter { accounts.contains($0.key) }
            }
        }
    }
}

import Domain
import Foundation

@testable import Features

/// A store in memory. Its observations stay open and give every later value.
@MainActor
final class StubFeeds: SocialFeeds {
    private struct Watcher {
        let kind: SocialRecordKind
        let yield: @MainActor () -> Void
    }

    private var saved: [SocialRecordKind: [String: Date]] = [:]
    private(set) var records: [SocialRecordKind: [(id: String, data: Data)]] = [:]
    private var watchers: [Watcher] = []
    var conversations = SocialPage(entries: []) { didSet { for watch in pages { watch.yield(conversations) } } }
    private var pages: [AsyncThrowingStream<SocialPage, any Error>.Continuation] = []
    private(set) var loads: [Int] = []
    private(set) var reads = 0
    /// What the server answers to a request to mark a conversation read, each time.
    var read: () async throws -> Conversation = { throw TimelineLoadError.unreachable }

    func values<Value: Decodable>(_ kind: SocialRecordKind, as type: Value.Type) -> [Value] {
        (records[kind] ?? []).compactMap { try? JSONDecoder().decode(type, from: $0.data) }
    }

    nonisolated func records<Value: Codable & Equatable & Sendable>(
        _ kind: SocialRecordKind, id: String?, as type: Value.Type
    ) -> AsyncThrowingStream<[SocialRecord<Value>], any Error> {
        AsyncThrowingStream { continuation in
            Task { @MainActor in
                let watcher = Watcher(kind: kind) {
                    let found = (self.records[kind] ?? []).filter { id == nil || $0.id == id }
                    continuation.yield(
                        found.compactMap { record in
                            (try? JSONDecoder().decode(type, from: record.data)).map {
                                SocialRecord(id: record.id, value: $0)
                            }
                        })
                }
                watchers.append(watcher)
                watcher.yield()
            }
        }
    }

    @MainActor func save<Value: Codable & Equatable & Sendable>(
        _ new: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool, unlessSavedSince start: Date
    ) async throws {
        let new = new.filter { saved[kind]?[$0.id] ?? .distantPast <= start }
        for record in new { saved[kind, default: [:]][record.id] = .now }
        let ids = Set(new.map(\.id))
        let kept = replacing ? [] : (records[kind] ?? []).filter { !ids.contains($0.id) }
        records[kind] = kept + new.map { ($0.id, try! JSONEncoder().encode($0.value)) }
        for watcher in watchers where watcher.kind == kind { watcher.yield() }
    }

    @MainActor func forget(_ kind: SocialRecordKind, id: String) async throws {
        records[kind]?.removeAll { $0.id == id }
        for watcher in watchers where watcher.kind == kind { watcher.yield() }
    }

    nonisolated func observe(_ feed: SocialFeed) -> AsyncThrowingStream<SocialPage, any Error> {
        AsyncThrowingStream { continuation in
            Task { @MainActor in
                pages.append(continuation)
                continuation.yield(conversations)
            }
        }
    }

    @MainActor func load(_ feed: SocialFeed, cursor: String?, pages: Int) async throws -> Int {
        loads.append(pages)
        return pages
    }

    @MainActor func markRead(_ id: String) async throws -> Conversation {
        reads += 1
        return try await read()
    }

    nonisolated func observe(post id: String) -> AsyncThrowingStream<TimelineItem?, any Error> {
        AsyncThrowingStream { $0.finish() }
    }
    nonisolated func observeDisplayStates() -> AsyncThrowingStream<[String: PostDisplayState], any Error> {
        AsyncThrowingStream { $0.finish() }
    }
    func refreshes(for target: SocialRefresh) async -> AsyncStream<Void> { AsyncStream { $0.finish() } }
    func saveDisplayState(_ state: PostDisplayState, of postID: String) async throws {}
    func account(_ id: String) async -> Account? { nil }
    func remove(_ id: String, from feed: SocialFeed) async throws {}
    func hide(_ id: String) async throws {}
}

/// Waits until `condition` holds, or gives up after a while.
@MainActor func eventually(_ condition: () -> Bool) async -> Bool {
    for _ in 0..<10_000 {
        if condition() { return true }
        await Task.yield()
    }
    return condition()
}

/// Holds whoever waits until it is opened.
@MainActor final class Gate {
    private(set) var isOpen = false
    private(set) var waiting = 0

    func open() { isOpen = true }

    func pass() async {
        waiting += 1
        while !isOpen { await Task.yield() }
    }
}

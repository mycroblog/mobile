import Domain
import Foundation
import Synchronization

@testable import Features

/// The notifications of a server in memory, which records what it is asked to mark as read.
final class StubNotifications: ReaderSync, ReaderStore {
    struct State {
        var isOffline = false
        var through: [String] = []
        var alone: [[String]] = []
    }

    let state = Mutex(State())
    private let snapshots = AsyncThrowingStream<NotificationSnapshot, any Error>.makeStream()
    var store: StubNotifications { self }

    var through: [String] { state.withLock(\.through) }
    var alone: [[String]] { state.withLock(\.alone) }

    func show(_ items: [NotificationItem], unreadCount: Int) {
        snapshots.continuation.yield(
            NotificationSnapshot(items: items, unreadCount: unreadCount, hasOlder: false, wasLoaded: true))
    }

    func observeNotifications(in context: ReaderContext) -> AsyncThrowingStream<NotificationSnapshot, any Error> {
        snapshots.stream
    }

    private func isOffline(_ record: (inout State) -> Void) -> Bool {
        state.withLock {
            record(&$0)
            return $0.isOffline
        }
    }

    @concurrent func markNotifications(through id: String, in context: ReaderContext) async throws {
        if isOffline({ $0.through.append(id) }) { throw TimelineLoadError.unreachable }
    }
    @concurrent func readNotifications(_ ids: [String], in context: ReaderContext) async throws -> Set<String> {
        isOffline { $0.alone.append(ids) } ? Set(ids) : []
    }
    @concurrent func refreshNotifications(in context: ReaderContext) async throws {
        if isOffline({ _ in }) { throw TimelineLoadError.unreachable }
    }

    @concurrent func loadOlderNotifications(in context: ReaderContext) async throws {}
    @concurrent func resolveNotification(_ id: String, in context: ReaderContext) async throws -> NotificationItem? {
        nil
    }
    @concurrent func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {}
    @concurrent func follow(_ timeline: PublicTimeline, in context: ReaderContext) async throws {}
    @concurrent func refresh(_ timeline: PublicTimeline, in context: ReaderContext) async throws {}
    @concurrent func loadOlder(_ timeline: PublicTimeline, in context: ReaderContext) async throws {}
    @concurrent func refreshThread(of postID: String, in context: ReaderContext) async throws {}
    func observe(_ timeline: PublicTimeline, in context: ReaderContext)
        -> AsyncThrowingStream<TimelineSnapshot, any Error>
    { AsyncThrowingStream { $0.finish() } }
    func observeThread(of postID: String, in context: ReaderContext)
        -> AsyncThrowingStream<ThreadSnapshot, any Error>
    { AsyncThrowingStream { $0.finish() } }
    func readingPosition(of timeline: PublicTimeline, in context: ReaderContext) async throws -> ReadingPosition? {
        nil
    }
    func displayStates(in context: ReaderContext) async throws -> [String: PostDisplayState] { [:] }
    func observeDisplayStates(in context: ReaderContext)
        -> AsyncThrowingStream<[String: PostDisplayState], any Error>
    { AsyncThrowingStream { $0.finish() } }
    func saveReadingPosition(_ position: ReadingPosition?, of timeline: PublicTimeline, in context: ReaderContext)
        async throws
    {}
    func saveDisplayState(_ state: PostDisplayState, of postID: String, in context: ReaderContext) async throws {}
    func forget(_ context: ReaderContext) async throws {}
    func prune() async throws {}
    func prune(keeping kept: Set<String>, in context: ReaderContext) async throws {}
}

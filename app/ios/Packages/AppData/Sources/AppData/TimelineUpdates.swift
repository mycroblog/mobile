import API
import Domain
import Foundation

/// A timeline source that can stay connected between page reads.
public protocol TimelineStreamSource: TimelineSource {
    func stream(
        _ timeline: PublicTimeline, in context: ReaderContext,
        receive: @Sendable (TimelineEvent) async throws -> Void
    ) async throws
}

extension RemoteTimelineSource: TimelineStreamSource {
    public func stream(
        _ timeline: PublicTimeline, in context: ReaderContext,
        receive: @Sendable (TimelineEvent) async throws -> Void
    ) async throws {
        try await client(of: context).stream(timeline, receive: receive)
    }
}

extension TimelineSync {
    /// The stream replays nothing. On each connection, catch up before handling the events that followed the open.
    @concurrent public func follow(_ timeline: PublicTimeline, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any TimelineStreamSource else { return }
        try await updates.run(serialized: false) {
            try await source.stream(timeline, in: context) { event in
                try await self.apply(event, to: timeline, in: context)
            }
        }
    }

    public func apply(_ event: TimelineEvent, to timeline: PublicTimeline, in context: ReaderContext) async throws {
        switch event {
        case .connected:
            try await refresh(timeline, in: context)
            if timeline == .home { try await applyNotificationStream(in: context) }
        case .notification(let item):
            if timeline == .home { try await applyNotificationStream(item, in: context) }
        case .notificationsRead(let marker):
            guard timeline == .home, context.isSignedIn else { return }
            try await updates.run { [store] in try await store.markNotifications(marker, in: context) }
        case .update(let page):
            try await updates.run { [store] in try await store.receive(page, addingTo: timeline, in: context) }
        case .edit(let page):
            try await updates.run { [store] in try await store.receive(page, addingTo: nil, in: context) }
        case .delete(let id):
            try await updates.run { [store] in try await store.deletePost(id, in: context) }
        }
    }
}

/// A page requested before a live update must finish writing before that update. One queue per account
/// serializes the read-modify-write operations across its timelines and threads. The stream itself never
/// occupies the queue, and signing out cancels and drains it before the store forgets the account.
actor TimelineUpdates {
    private var pending: [UUID: Task<Void, any Error>] = [:]
    private var last: UUID?
    private var stopped = false

    func run(serialized: Bool = true, _ operation: @escaping @Sendable () async throws -> Void) async throws {
        guard !stopped else { throw CancellationError() }
        try Task.checkCancellation()
        let previous = serialized ? last.flatMap { pending[$0] } : nil
        let id = UUID()
        let task = Task {
            _ = await previous?.result
            try Task.checkCancellation()
            try await operation()
        }
        pending[id] = task
        if serialized { last = id }
        defer { pending[id] = nil }
        try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    func stop() async {
        stopped = true
        let tasks = pending.values
        for task in tasks { task.cancel() }
        for task in tasks { _ = await task.result }
    }
}

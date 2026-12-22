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
            if timeline == .home {
                await updates.refresh(.reconnect, in: context)
                try await applyNotificationStream(in: context)
                await refreshExclusions(in: context)
            }
        case .social(let feed, let page):
            guard timeline == .home, context.isSignedIn else { return }
            try await updates.run { [store] in
                // The thread of a conversation may be open, also when the list of conversations was never read. It has
                // the message before the list does, so that the list never names one that the thread lacks.
                for case .conversation(let conversation) in page.entries {
                    let latest = conversation.latest
                    let message = PostPage(
                        posts: [latest.post], accounts: [latest.author], entryIDs: [latest.post.id], nextCursor: nil)
                    try await store.addReply(message, in: context)
                }
                try await store.writeSocial(page, feed: feed, cursor: nil, in: context, live: true)
            }
        case .refresh(let target):
            guard timeline == .home, context.isSignedIn else { return }
            await updates.refresh(target, in: context)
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
/// serializes the read-modify-write operations across its timelines and threads. Page loads name a lane: loads of
/// different lanes do not wait for each other, while an operation without a lane waits for all before it and holds
/// back all after it. The stream itself never occupies the queue, and signing out cancels and drains it before the
/// store forgets the account.
actor TimelineUpdates {
    private var pending: [UUID: Task<Void, any Error>] = [:]
    private var last: UUID?
    /// The last load of each lane since `last`.
    private var lanes: [String: UUID] = [:]
    private var stopped = false
    private var observers: [UUID: (ReaderContext, SocialRefresh, AsyncStream<Void>.Continuation)] = [:]

    func refreshes(for target: SocialRefresh, in context: ReaderContext) -> AsyncStream<Void> {
        let (stream, continuation) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
        guard !stopped else {
            continuation.finish()
            return stream
        }
        let id = UUID()
        observers[id] = (context, target, continuation)
        continuation.onTermination = { [weak self] _ in
            Task { await self?.removeObserver(id) }
        }
        return stream
    }

    private func removeObserver(_ id: UUID) { observers[id] = nil }

    func refresh(_ target: SocialRefresh, in context: ReaderContext) {
        for (reader, expected, continuation) in observers.values
        where reader == context && (target == .reconnect || target == expected) {
            continuation.yield()
        }
    }

    func run(
        lane: String? = nil, serialized: Bool = true, _ operation: @escaping @Sendable () async throws -> Void
    ) async throws {
        guard !stopped else { throw CancellationError() }
        try Task.checkCancellation()
        var earlier: [UUID] = []
        if serialized {
            earlier = [last].compactMap(\.self)
            if let lane { earlier += [lanes[lane]].compactMap(\.self) } else { earlier += lanes.values }
        }
        let previous = earlier.compactMap { pending[$0] }
        let id = UUID()
        let task = Task {
            for task in previous { _ = await task.result }
            try Task.checkCancellation()
            try await operation()
        }
        pending[id] = task
        if serialized {
            if let lane {
                lanes[lane] = id
            } else {
                last = id
                lanes = [:]
            }
        }
        defer { pending[id] = nil }
        try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    func stop() async {
        stopped = true
        for (_, _, continuation) in observers.values { continuation.finish() }
        observers.removeAll()
        let tasks = pending.values
        for task in tasks { task.cancel() }
        for task in tasks { _ = await task.result }
    }
}

import API
import Domain
import Foundation
import Synchronization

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
    /// The stream replays nothing, so each connection begins with catching up. The events that follow do not wait for
    /// that: new posts and notifications join their lists once these were read, and the rest is written as it comes.
    @concurrent public func follow(_ timeline: PublicTimeline, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any TimelineStreamSource else { return }
        let lists = [timeline.rawValue] + (timeline == .home ? [TimelineStore.notificationList] : [])
        try await updates.run { [store, updates] in
            let (connections, connected) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask {
                    for await _ in connections {
                        try await Self.retrying { try await self.catchUp(timeline, in: context) }
                    }
                }
                group.addTask {
                    let holds = Mutex([String: Int]())
                    defer {
                        for (list, hold) in holds.withLock({ $0 }) { store.journal.drop(hold, of: list, in: context) }
                        connected.finish()
                    }
                    try await source.stream(timeline, in: context) { event in
                        guard case .connected = event else {
                            return try await self.apply(event, to: timeline, in: context)
                        }
                        for list in lists {
                            let hold = store.journal.hold(list, in: context)
                            holds.withLock { $0[list] = hold }
                        }
                        if timeline == .home { await updates.refresh(.reconnect, in: context) }
                        connected.yield()
                    }
                }
                try await group.waitForAll()
            }
        }
    }

    /// Reads what no stream brought. Neither list waits for the other.
    private func catchUp(_ timeline: PublicTimeline, in context: ReaderContext) async throws {
        guard timeline == .home else { return try await refresh(timeline, in: context) }
        async let notifications: Void = catchUpNotifications(in: context)
        try await refresh(timeline, in: context)
        try await notifications
        await refreshExclusions(in: context)
    }

    /// Repeats `operation` until it no longer fails for a reason that passes, waiting longer each time.
    private static func retrying(_ operation: () async throws -> Void) async throws {
        var attempt = 0
        while true {
            var wait = 1 << min(attempt, 5)
            do {
                return try await operation()
            } catch OAuthError.rateLimited(let seconds), TimelineLoadError.rateLimited(let seconds) {
                wait = max(wait, seconds ?? 0)
            } catch TimelineLoadError.problem(_, let status) where status >= 500 {
            } catch OAuthError.unreachable, TimelineLoadError.unreachable, is URLError {
            }
            attempt += 1
            try await Task.sleep(for: .seconds(wait))
        }
    }

    /// Puts the post that the reader sent on top of Home.
    func addOwn(_ page: PostPage, in context: ReaderContext) async throws {
        try await updates.write { [store] in try await store.receive(page, addingTo: .home, own: true, in: context) }
    }

    public func apply(_ event: TimelineEvent, to timeline: PublicTimeline, in context: ReaderContext) async throws {
        switch event {
        case .connected:
            if timeline == .home { await updates.refresh(.reconnect, in: context) }
            try await catchUp(timeline, in: context)
        case .social(let feed, let page):
            guard timeline == .home, context.isSignedIn else { return }
            try await updates.write { [store] in
                // The thread of a conversation may be open, also when the list of conversations was never read. It has
                // the message before the list does, so that the list never names one that the thread lacks.
                for case .conversation(let conversation) in page.entries {
                    let latest = conversation.latest
                    let message = PostPage(
                        posts: [latest.post], accounts: [latest.author], entryIDs: [latest.post.id], nextCursor: nil)
                    try await store.addReply(message, in: context)
                }
                try await store.receive(page, in: feed, of: context)
            }
        case .refresh(let target):
            guard timeline == .home, context.isSignedIn else { return }
            await updates.refresh(target, in: context)
        case .notification(let item):
            if timeline == .home { try await receive(item, in: context) }
        case .notificationsRead(let marker):
            guard timeline == .home, context.isSignedIn else { return }
            try await updates.write { [store] in try await store.markNotifications(marker, in: context) }
        case .update(let page):
            try await updates.write { [store] in try await store.receive(page, addingTo: timeline, in: context) }
        case .edit(let page):
            try await updates.write { [store] in try await store.receive(page, addingTo: nil, in: context) }
        case .delete(let id):
            try await updates.write { [store] in try await store.deletePost(id, in: context) }
        }
    }
}

/// What reads and writes for one account. Requests run side by side: the journal of the store tells each answer what is
/// newer than it. The writes of events and of the reader's own actions keep their order in a queue that never waits for
/// a request. Signing out cancels and drains all of it before the store forgets the account.
actor TimelineUpdates {
    private var pending: [UUID: Task<Void, any Error>] = [:]
    private var lastWrite: UUID?
    /// What `soon` holds until its burst is over.
    private var due = Set<String>()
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

    /// Runs `operation`, which makes a request, beside everything else.
    func run(_ operation: @escaping @Sendable () async throws -> Void) async throws {
        try await finish(try start(operation))
    }

    /// Runs `operation`, which writes and makes no request, after the writes before it.
    func write(_ operation: @escaping @Sendable () async throws -> Void) async throws {
        let previous = lastWrite.flatMap { pending[$0] }
        let id = try start {
            _ = await previous?.result
            try Task.checkCancellation()
            try await operation()
        }
        lastWrite = id
        try await finish(id)
    }

    /// Runs `operation` once for all the calls with `name` that come within a moment. Nobody waits for it, and one that
    /// fails is left to the next refresh.
    func soon(_ name: String, _ operation: @escaping @Sendable () async throws -> Void) {
        guard !stopped, due.insert(name).inserted else { return }
        Task {
            try? await run {
                try await Task.sleep(for: Self.burst)
                await self.begin(name)
                try await operation()
            }
        }
    }

    private static let burst = Duration.milliseconds(300)

    /// A call from now on is about something that the operation may no longer see.
    private func begin(_ name: String) { due.remove(name) }

    private func start(_ operation: @escaping @Sendable () async throws -> Void) throws -> UUID {
        guard !stopped else { throw CancellationError() }
        try Task.checkCancellation()
        let id = UUID()
        pending[id] = Task { try await operation() }
        return id
    }

    private func finish(_ id: UUID) async throws {
        guard let task = pending[id] else { return }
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

import Domain
import Foundation
import Observation

/// The state of the screen of a timeline: what the store holds of it (ADR-0008 §1), and whether it is being
/// read from the server or failed to be.
@Observable
public final class TimelineModel {
    /// What the screen shows, apart from the posts.
    public enum Status: Hashable, Sendable {
        /// Nothing is being read.
        case idle
        /// The newest posts are being read.
        case refreshing
        /// An older page is being read, by a list that reads one thing at a time.
        case loadingOlder
        /// Reading failed for `error`; trying again is allowed from `retryAt` on, or at once when it is nil.
        case failed(TimelineLoadError, retryAt: Date?)
    }

    /// What the end of the list shows.
    public enum OlderPage: Hashable, Sendable {
        case idle, loading
        /// Reading the page failed for `error`; trying again is allowed from `retryAt` on, or at once when it is nil.
        case failed(TimelineLoadError, retryAt: Date?)
    }

    /// How long a timeline that no stream follows counts as current.
    static let freshness: TimeInterval = 300

    public let timeline: PublicTimeline
    public let context: ReaderContext
    /// The posts, newest first, as the store holds them.
    public private(set) var items: [TimelineItem] = []
    /// Whether an older page may follow the last post.
    public private(set) var hasOlder = false
    /// Whether the store has ever held the timeline.
    public private(set) var wasLoaded = false
    public private(set) var status: Status = .idle
    /// The end of the list, apart from its head: a page older than the last post, or why reading it failed.
    public private(set) var older: OlderPage = .idle
    /// How many older pages arrived, so that the end of the list asks again after a page that added no visible post.
    public private(set) var olderPages = 0
    /// Whether the older posts were cut from the store, so that the last post shown is not the oldest one.
    public private(set) var isCutShort = false
    /// Whether the store could not be read. ``reopen()`` reads it again.
    public private(set) var storeFailed = false
    /// Changes when the store has to be read again: the screen runs the model once for each value.
    public private(set) var attempt = 0
    /// Where the reader was when the screen was last left, read once from the store.
    public private(set) var savedPosition: ReadingPosition?
    /// Whether the store has been read, so that the saved position can be restored.
    public private(set) var hasReadStore = false
    /// The posts whose content warning the reader opened.
    public private(set) var openedContentWarnings: Set<String> = []
    /// The posts whose hidden media the reader showed.
    public private(set) var shownMedia: Set<String> = []

    @ObservationIgnored private let sync: any ReaderSync
    @ObservationIgnored private let onUnavailable: () -> Void
    /// When the newest posts last arrived; a request that was interrupted does not count.
    @ObservationIgnored private var refreshedAt: Date?
    /// The request belongs to the model, not to the screen that asked for it: leaving the screen does not cancel it.
    @ObservationIgnored private var refreshing: Task<Void, Never>?

    /// The model of `timeline` of `context`, kept in step by `sync`; `onUnavailable` is called when the server
    /// answers that it does not offer the timeline.
    public init(
        timeline: PublicTimeline,
        context: ReaderContext,
        sync: any ReaderSync,
        onUnavailable: @escaping () -> Void = {}
    ) {
        self.timeline = timeline
        self.context = context
        self.sync = sync
        self.onUnavailable = onUnavailable
    }

    /// Shows the store's timeline and follows its changes until the task is cancelled; until the timeline was read from
    /// the server, and when what no stream follows is old, it also refreshes it (ADR-0008 §3). The screen runs it while
    /// it is shown.
    public func run() async {
        if !hasReadStore {
            savedPosition = try? await sync.store.readingPosition(of: timeline, in: context)
            let states = (try? await sync.store.displayStates(in: context)) ?? [:]
            openedContentWarnings = Set(states.filter { $0.value.isContentOpen }.keys)
            shownMedia = Set(states.filter { $0.value.isMediaShown }.keys)
        }
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.observeStore() }
            group.addTask { await self.observeDisplayStates() }
            group.addTask { await self.refreshIfStale() }
        }
    }

    /// Refreshes a timeline that was never read from the server, or that no stream keeps current. The screen calls it
    /// when it is shown and when the app comes back.
    public func refreshIfStale() async {
        if let refreshedAt, context.isSignedIn || refreshedAt.timeIntervalSinceNow > -Self.freshness { return }
        await refresh()
    }

    /// Reads the store again after it failed.
    public func reopen() {
        storeFailed = false
        attempt += 1
    }

    // The same model can be visible in multiple windows. Each visible window keeps one subscription alive;
    // the last window leaving cancels the connection, even during a retry delay.
    @ObservationIgnored private var followers: [UUID: AsyncStream<Void>.Continuation] = [:]
    @ObservationIgnored private var stream: Task<Void, Never>?

    func followWhileVisible() async {
        guard context.isSignedIn, !Task.isCancelled else { return }
        let id = UUID()
        let (lifetime, continuation) = AsyncStream<Void>.makeStream()
        followers[id] = continuation
        if stream == nil {
            stream = Task { [weak self, sync, timeline, context] in
                do {
                    try await sync.follow(timeline, in: context)
                } catch TimelineLoadError.notFound {
                    if !Task.isCancelled, timeline != .home { self?.onUnavailable() }
                } catch {
                    // A terminal stream failure still allows the reader to refresh by hand.
                }
                if !Task.isCancelled { self?.stopFollowing() }
            }
        }
        for await _ in lifetime {}
        followers[id] = nil
        if followers.isEmpty { stopFollowing() }
    }

    func stopFollowing() {
        stream?.cancel()
        stream = nil
        for continuation in followers.values { continuation.finish() }
        followers.removeAll()
    }

    /// Follows what the reader opened or showed, which another screen of the same post may change.
    private func observeDisplayStates() async {
        do {
            for try await states in sync.store.observeDisplayStates(in: context) {
                openedContentWarnings = Set(states.filter { $0.value.isContentOpen }.keys)
                shownMedia = Set(states.filter { $0.value.isMediaShown }.keys)
            }
        } catch {}
    }

    private func observeStore() async {
        do {
            for try await snapshot in sync.store.observe(timeline, in: context) {
                items = snapshot.items
                hasOlder = snapshot.hasOlder
                wasLoaded = snapshot.wasLoaded
                isCutShort = snapshot.isCutShort
                hasReadStore = true
                storeFailed = false
            }
        } catch {
            guard !Task.isCancelled else { return }
            hasReadStore = true
            storeFailed = true
        }
    }

    /// Whether the newest posts can be read now: nothing is being read, and the rate limit allows it.
    public var canRefresh: Bool {
        if refreshing != nil { return false }
        if case .failed(_, let retryAt?) = status, retryAt > .now { return false }
        return true
    }

    /// Reads the newest posts; used when the timeline is opened, pulled to refresh, and tried again. A call while they
    /// are being read waits for that answer.
    public func refresh() async {
        if let refreshing { return await refreshing.value }
        guard canRefresh else { return }
        status = .refreshing
        let work = Task {
            let result = await load { [sync, timeline, context] in try await sync.refresh(timeline, in: context) }
            switch result {
            case .success: refreshedAt = .now
            case .failure(let error): status = .failed(error, retryAt: Self.retryDate(for: error))
            case nil: break
            }
            if status == .refreshing { status = .idle }
            refreshing = nil
        }
        refreshing = work
        await work.value
    }

    /// Reads the newest posts for a reader who pulled the list, and gives the posts the store holds then. ``items`` may
    /// follow a little later. A list that is made again cancels its pull, but not this.
    public func pull() async -> [TimelineItem] {
        await Task {
            await refresh()
            do {
                for try await snapshot in sync.store.observe(timeline, in: context) { return snapshot.items }
            } catch {}
            return items
        }.value
    }

    /// Reads the page older than the last post; used at the end of the list, and to try a page that failed again. The
    /// sync puts it in line with a refresh.
    public func loadOlder() async {
        guard hasOlder, older != .loading else { return }
        if case .failed(_, let retryAt?) = older, retryAt > .now { return }
        older = .loading
        let result = await load { [sync, timeline, context] in try await sync.loadOlder(timeline, in: context) }
        switch result {
        case .success:
            olderPages += 1
            older = .idle
        case .failure(let error): older = .failed(error, retryAt: Self.retryDate(for: error))
        case nil: older = .idle
        }
    }

    /// Why the older page failed, while it did.
    var olderFailure: TimelineLoadError? {
        if case .failed(let error, _) = older { error } else { nil }
    }

    /// When the server allows trying the older page again.
    var olderRetryAt: Date? {
        if case .failed(_, let retryAt) = older { retryAt } else { nil }
    }

    /// Tries the newest posts again, once the rate limit allows it.
    public func retry() async {
        guard case .failed = status else { return }
        await refresh()
    }

    /// The outcome of `operation`, or nil when it was cancelled.
    private func load(
        _ operation: @escaping @Sendable () async throws -> Void
    ) async -> Result<Void, TimelineLoadError>? {
        do {
            try await operation()
            return .success(())
        } catch is CancellationError {
            return nil
        } catch let error as TimelineLoadError {
            if error == .notFound, timeline != .home { onUnavailable() }
            return .failure(error)
        } catch {
            return .failure(.invalidAnswer)
        }
    }

    private static func retryDate(for error: TimelineLoadError) -> Date? {
        guard case .rateLimited(let seconds?) = error, seconds > 0 else { return nil }
        return Date.now.addingTimeInterval(TimeInterval(seconds))
    }

    /// Opens the content warning of the entry `id`, or closes it again; the choice is kept across launches.
    public func toggleContentWarning(of id: String) {
        if openedContentWarnings.remove(id) == nil { openedContentWarnings.insert(id) }
        saveDisplayState(of: id)
    }

    /// Shows the hidden media of the entry `id`, or hides them again; the choice is kept across launches.
    public func toggleMedia(of id: String) {
        if shownMedia.remove(id) == nil { shownMedia.insert(id) }
        saveDisplayState(of: id)
    }

    private func saveDisplayState(of id: String) {
        let state = PostDisplayState(
            isContentOpen: openedContentWarnings.contains(id), isMediaShown: shownMedia.contains(id))
        Task { [sync, context] in
            try? await sync.saveDisplayState(state, of: id, in: context)
        }
    }

    /// Saves `position` as where the reader is, or forgets it with nil.
    public func save(position: ReadingPosition?) {
        guard position != savedPosition else { return }
        savedPosition = position
        Task { [sync, timeline, context] in
            try? await sync.saveReadingPosition(position, of: timeline, in: context)
        }
    }
}

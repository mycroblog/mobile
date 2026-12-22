import Domain
import Foundation
import Observation

/// The state of the screen of a post's thread (#43): what the store holds of it (ADR-0008 §1), whether it is being
/// read from the server or failed to be, and what the reader opened of its posts.
@Observable
public final class ThreadModel {
    /// What the screen shows, apart from the posts.
    public enum Status: Hashable, Sendable {
        /// Nothing is being read.
        case idle
        /// The post and its thread are being read.
        case refreshing
        /// Reading failed for `error`; trying again is allowed from `retryAt` on, or at once when it is nil.
        case failed(TimelineLoadError, retryAt: Date?)
    }

    /// The ID of the opened post.
    public let postID: String
    public let context: ReaderContext
    /// The posts of the thread in order: the ancestors, the post, the descendants.
    public private(set) var items: [ThreadItem] = []
    /// Whether the thread was ever read from the server.
    public private(set) var wasLoaded = false
    /// Whether the server answered that the post is gone or that the reader may not see it.
    public private(set) var isGone = false
    public private(set) var status: Status = .idle
    /// Whether the store has been read.
    public private(set) var hasReadStore = false
    /// The posts whose content warning the reader opened, by post ID.
    public private(set) var openedContentWarnings: Set<String> = []
    /// The posts whose hidden media the reader showed, by post ID.
    public private(set) var shownMedia: Set<String> = []
    @ObservationIgnored private let sync: any ReaderSync
    /// Whether the store could not be read. ``reopen()`` reads it again.
    public private(set) var storeFailed = false
    /// Changes when the store has to be read again: the screen runs the model once for each value.
    public private(set) var attempt = 0
    /// The request belongs to the model, not to the screen that asked for it: leaving the screen does not cancel it.
    @ObservationIgnored private var refreshing: Task<Void, Never>?

    /// The model of the thread of the post `postID` of `context`, kept in step by `sync`.
    public init(postID: String, context: ReaderContext, sync: any ReaderSync) {
        self.postID = postID
        self.context = context
        self.sync = sync
    }

    /// The opened post, once the store has it.
    public var focus: ThreadItem? { items.first { $0.entry.role == .focus } }

    /// Whether `message` has its place in this thread: it is shown, or answers the opened post or one below it.
    public func takes(_ message: Post) -> Bool {
        guard message.id != postID, message.inReplyToID != postID else { return true }
        return items.contains {
            $0.id == message.id || ($0.id == message.inReplyToID && $0.entry.role == .descendant)
        }
    }

    /// Shows the store's thread and follows its changes until the task is cancelled, and reads the thread from the
    /// server: no stream delivers its replies (ADR-0008 §4). The screen runs it each time it is shown.
    public func run() async {
        if !hasReadStore {
            let states = (try? await sync.store.displayStates(in: context)) ?? [:]
            openedContentWarnings = Set(states.filter { $0.value.isContentOpen }.keys)
            shownMedia = Set(states.filter { $0.value.isMediaShown }.keys)
        }
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.observeStore() }
            group.addTask { await self.observeDisplayStates() }
            group.addTask { await self.refresh() }
        }
    }

    /// Reads the store again after it failed.
    public func reopen() {
        storeFailed = false
        attempt += 1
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
            for try await snapshot in sync.store.observeThread(of: postID, in: context) {
                items = snapshot.items
                wasLoaded = snapshot.wasLoaded
                isGone = snapshot.isGone
                hasReadStore = true
                storeFailed = false
            }
        } catch {
            guard !Task.isCancelled else { return }
            hasReadStore = true
            storeFailed = true
        }
    }

    /// Whether the thread can be read now: nothing is being read, and the rate limit allows it.
    public var canRefresh: Bool {
        if refreshing != nil { return false }
        if case .failed(_, let retryAt?) = status, retryAt > .now { return false }
        return true
    }

    /// Reads the post and its thread again; used when the thread is shown, pulled to refresh, and tried again. A call
    /// while it is being read waits for that answer.
    public func refresh() async {
        if let refreshing { return await refreshing.value }
        guard canRefresh else { return }
        status = .refreshing
        let work = Task {
            status = await read()
            refreshing = nil
        }
        refreshing = work
        await work.value
    }

    /// Reads the thread, and says what the screen shows after it.
    private func read() async -> Status {
        do {
            try await sync.refreshThread(of: postID, in: context)
            return .idle
        } catch is CancellationError {
            return .idle
        } catch TimelineLoadError.notFound {
            // A post that is gone says so from the store; it is not a failure to try again.
            isGone = true
            return .idle
        } catch let error as TimelineLoadError {
            return .failed(error, retryAt: Self.retryDate(for: error))
        } catch {
            return .failed(.invalidAnswer, retryAt: nil)
        }
    }

    private static func retryDate(for error: TimelineLoadError) -> Date? {
        guard case .rateLimited(let seconds?) = error, seconds > 0 else { return nil }
        return Date.now.addingTimeInterval(TimeInterval(seconds))
    }

    /// Opens the content warning of the post `id`, or closes it again; the choice is kept across launches.
    public func toggleContentWarning(of id: String) {
        if openedContentWarnings.remove(id) == nil { openedContentWarnings.insert(id) }
        saveDisplayState(of: id)
    }

    /// Shows the hidden media of the post `id`, or hides them again; the choice is kept across launches.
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
}

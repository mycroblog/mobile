import AppData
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
    /// The post at the top of the screen, kept while the session lives so that a width change, which may build the
    /// screen again, keeps the reader's place; nil until the reader scrolls, when the opened post is at the top.
    public var topPostID: String?

    @ObservationIgnored private let sync: TimelineSync
    @ObservationIgnored private var didRefreshOnOpen = false
    @ObservationIgnored private var isWorking = false

    /// The model of the thread of the post `postID` of `context`, kept in step by `sync`.
    public init(postID: String, context: ReaderContext, sync: TimelineSync) {
        self.postID = postID
        self.context = context
        self.sync = sync
    }

    /// The opened post, once the store has it.
    public var focus: ThreadItem? { items.first { $0.entry.role == .focus } }

    /// Shows the store's thread and follows its changes until the task is cancelled; the first time, it also reads the
    /// thread from the server. The screen runs it while it is shown.
    public func run() async {
        if !hasReadStore {
            let states = (try? await sync.store.displayStates(in: context)) ?? [:]
            openedContentWarnings = Set(states.filter { $0.value.isContentOpen }.keys)
            shownMedia = Set(states.filter { $0.value.isMediaShown }.keys)
        }
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.observeStore() }
            group.addTask { await self.observeDisplayStates() }
            if !didRefreshOnOpen {
                didRefreshOnOpen = true
                group.addTask { await self.refresh() }
            }
        }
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
            }
        } catch {
            hasReadStore = true
        }
    }

    /// Whether the thread can be read now: nothing is being read, and the rate limit allows it.
    public var canRefresh: Bool {
        if isWorking { return false }
        if case .failed(_, let retryAt?) = status, retryAt > .now { return false }
        return true
    }

    /// Reads the post and its thread again; used when the thread is opened, pulled to refresh, and tried again.
    public func refresh() async {
        guard canRefresh else { return }
        isWorking = true
        status = .refreshing
        defer { isWorking = false }
        do {
            try await sync.refreshThread(of: postID, in: context)
            status = .idle
        } catch is CancellationError {
            status = .idle
        } catch let error as TimelineLoadError {
            // A post that is gone says so from the store; it is not a failure to try again.
            if error == .notFound {
                isGone = true
                status = .idle
            } else {
                status = .failed(error, retryAt: Self.retryDate(for: error))
            }
        } catch {
            status = .failed(.invalidAnswer, retryAt: nil)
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

/// Where the reader was in a timeline: the entry at the top of the screen, and how far it was scrolled past its top.
public struct ReadingPosition: Sendable, Hashable, Codable {
    /// The ID of the timeline's entry at the top.
    public var anchorID: String
    /// How many points the top of the screen was below the top of the anchor.
    public var offset: Double

    public init(anchorID: String, offset: Double = 0) {
        self.anchorID = anchorID
        self.offset = offset
    }
}

/// What the reader opened of a post: its content warning, and its hidden media. It is screen state, kept apart from
/// the post's record (ADR-0008 §2), so that reading the post again does not close them.
public struct PostDisplayState: Sendable, Hashable {
    public var isContentOpen: Bool
    public var isMediaShown: Bool

    public init(isContentOpen: Bool = false, isMediaShown: Bool = false) {
        self.isContentOpen = isContentOpen
        self.isMediaShown = isMediaShown
    }
}

/// What the store holds of one timeline.
public struct TimelineSnapshot: Sendable, Hashable {
    /// The items, newest first.
    public var items: [TimelineItem]
    /// Whether an older page may follow the last item.
    public var hasOlder: Bool
    /// Whether the timeline was ever loaded; an empty timeline that never was is still loading.
    public var wasLoaded: Bool
    /// Whether the store let the older posts go, so that the last item is not the oldest post of the server.
    public var isCutShort: Bool

    public init(items: [TimelineItem], hasOlder: Bool, wasLoaded: Bool, isCutShort: Bool = false) {
        self.items = items
        self.hasOlder = hasOlder
        self.wasLoaded = wasLoaded
        self.isCutShort = isCutShort
    }

    public static let empty = TimelineSnapshot(items: [], hasOlder: false, wasLoaded: false)
}

/// What the store holds of the thread around a post.
public struct ThreadSnapshot: Sendable, Hashable {
    /// The posts of the thread in order: the ancestors, the post, the descendants. Before the thread was read, the post
    /// alone when the store has it.
    public var items: [ThreadItem]
    /// Whether the thread was ever read from the server.
    public var wasLoaded: Bool
    /// Whether the server answered that the post is gone or that the reader may not see it.
    public var isGone: Bool

    public init(items: [ThreadItem], wasLoaded: Bool, isGone: Bool) {
        self.items = items
        self.wasLoaded = wasLoaded
        self.isGone = isGone
    }

    public static let empty = ThreadSnapshot(items: [], wasLoaded: false, isGone: false)
}

/// The records that a screen reads. Only the sync can change them (ADR-0008 §1).
public protocol ReaderStore: Sendable {
    func observeNotifications(in context: ReaderContext) -> AsyncThrowingStream<NotificationSnapshot, any Error>
    func observe(_ timeline: PublicTimeline, in context: ReaderContext) -> AsyncThrowingStream<
        TimelineSnapshot, any Error
    >
    func observeThread(of postID: String, in context: ReaderContext) -> AsyncThrowingStream<ThreadSnapshot, any Error>
    func readingPosition(of timeline: PublicTimeline, in context: ReaderContext) async throws -> ReadingPosition?
    func displayStates(in context: ReaderContext) async throws -> [String: PostDisplayState]
    func observeDisplayStates(in context: ReaderContext) -> AsyncThrowingStream<[String: PostDisplayState], any Error>
}

/// What the reader can ask the sync to do for its context.
public protocol ReaderSync: Sendable {
    associatedtype Store: ReaderStore
    var store: Store { get }

    @concurrent func refreshNotifications(in context: ReaderContext) async throws
    @concurrent func loadOlderNotifications(in context: ReaderContext) async throws
    @concurrent func resolveNotification(_ id: String, in context: ReaderContext) async throws -> NotificationItem?
    @concurrent func markNotifications(through id: String, in context: ReaderContext) async throws
    /// Takes `ids` out of the list as far as the server did, then throws the first failure.
    @concurrent func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws
    /// Marks `ids` read, at once in the store. Returns those the server did not take, which are unread again.
    @concurrent func readNotifications(_ ids: [String], in context: ReaderContext) async throws -> Set<String>

    /// Keeps a signed-in timeline current while a window shows it.
    @concurrent func follow(_ timeline: PublicTimeline, in context: ReaderContext) async throws
    @concurrent func refresh(_ timeline: PublicTimeline, in context: ReaderContext) async throws
    @concurrent func loadOlder(_ timeline: PublicTimeline, in context: ReaderContext) async throws
    @concurrent func refreshThread(of postID: String, in context: ReaderContext) async throws
    func saveReadingPosition(_ position: ReadingPosition?, of timeline: PublicTimeline, in context: ReaderContext)
        async throws
    func saveDisplayState(_ state: PostDisplayState, of postID: String, in context: ReaderContext) async throws
    func forget(_ context: ReaderContext) async throws
    func prune() async throws
    /// Cuts the lists of `context` during a session, but none near the entries `kept`, where readers are, and no thread
    /// of a post of `kept`.
    func prune(keeping kept: Set<String>, in context: ReaderContext) async throws
}

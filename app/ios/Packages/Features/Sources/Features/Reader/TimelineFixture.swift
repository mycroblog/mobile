#if DEBUG
    import Domain
    import Foundation

    /// A finite, offline reader for the canvas and tests. The store emits its initial state and finishes.
    nonisolated enum TimelineFixture: ReaderSync, ReaderStore {
        case loading
        case empty
        case offline
        case posts

        @MainActor func model() -> TimelineModel {
            TimelineModel(
                timeline: .local,
                context: ReaderContext(origin: URL(string: "https://my.example")!),
                sync: self
            )
        }

        var store: Self { self }

        func observeNotifications(in context: ReaderContext) -> AsyncThrowingStream<NotificationSnapshot, any Error> {
            AsyncThrowingStream { continuation in
                if self == .posts, let post = Self.items.first {
                    let item = NotificationItem(
                        id: "mention", kind: "mention", createdAt: post.post.createdAt, isRead: false,
                        account: post.author, status: post)
                    continuation.yield(
                        NotificationSnapshot(items: [item], unreadCount: 7, hasOlder: true, wasLoaded: true))
                } else {
                    continuation.yield(.empty)
                }
                continuation.finish()
            }
        }

        @concurrent func refreshNotifications(in context: ReaderContext) async throws {
            if self == .offline { throw TimelineLoadError.unreachable }
        }
        @concurrent func loadOlderNotifications(in context: ReaderContext) async throws {}
        @concurrent func resolveNotification(_ id: String, in context: ReaderContext) async throws -> NotificationItem?
        { nil }

        @concurrent func markNotifications(through id: String, in context: ReaderContext) async throws {
            if self == .offline { throw TimelineLoadError.unreachable }
        }

        @concurrent func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {
            if self == .offline { throw TimelineLoadError.unreachable }
        }

        @concurrent func readNotifications(_ ids: [String], in context: ReaderContext) async throws -> Set<String> {
            self == .offline ? Set(ids) : []
        }

        func observe(
            _ timeline: PublicTimeline, in context: ReaderContext
        ) -> AsyncThrowingStream<TimelineSnapshot, any Error> {
            AsyncThrowingStream { continuation in
                switch self {
                case .loading, .offline:
                    continuation.yield(.empty)
                case .empty:
                    continuation.yield(TimelineSnapshot(items: [], hasOlder: false, wasLoaded: true))
                case .posts:
                    continuation.yield(TimelineSnapshot(items: Self.items, hasOlder: false, wasLoaded: true))
                }
                continuation.finish()
            }
        }

        @concurrent func refresh(_ timeline: PublicTimeline, in context: ReaderContext) async throws {
            if self == .offline { throw TimelineLoadError.unreachable }
        }

        /// Media use the blurhash of shared/fixtures/timeline-page. No URL resolves over the network.
        private static var items: [TimelineItem] {
            let author = Account(
                id: "carol", displayName: [ContentRun(content: .text("Carol"))], handle: "@carol@remote.example",
                avatar: nil)
            let cover = MediaAttachment(
                id: "cover", kind: .image, description: "A book cover", preview: nil,
                blurhash: "LEHV6nWB2yk8pyo0adR*.7kCMdnj", aspectRatio: 1.5)
            let date = Date(timeIntervalSince1970: 1_800_000_000)
            let photo = Post(
                id: "photo", accountID: author.id, createdAt: date,
                content: [ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text("Weekend reading"))])],
                media: [cover], counts: PostCounts(replies: 1, boosts: 2, favourites: 3))
            let review = Post(
                id: "review", accountID: author.id, createdAt: date.addingTimeInterval(-60),
                contentWarning: [ContentRun(content: .text("Spoilers for the book"))],
                content: [ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text("The butler did it."))])],
                isSensitive: true, media: [cover])
            let excerpt = Post(
                id: "excerpt", accountID: author.id, createdAt: date.addingTimeInterval(-120),
                content: (1...5).map { chapter in
                    let text = "Chapter \(chapter). The last train had just left the station when the library opened."
                    return ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text(text))])
                })
            return [photo, review, excerpt].map { TimelineItem(id: $0.id, post: $0, author: author) }
        }

        func displayStates(in context: ReaderContext) async throws -> [String: PostDisplayState] { [:] }
        func observeDisplayStates(in context: ReaderContext) -> AsyncThrowingStream<
            [String: PostDisplayState], any Error
        > {
            AsyncThrowingStream { $0.finish() }
        }
        func observeThread(of postID: String, in context: ReaderContext) -> AsyncThrowingStream<
            ThreadSnapshot, any Error
        > {
            AsyncThrowingStream { $0.finish() }
        }
        func readingPosition(of timeline: PublicTimeline, in context: ReaderContext) async throws -> ReadingPosition? {
            nil
        }
        func saveReadingPosition(_ position: ReadingPosition?, of timeline: PublicTimeline, in context: ReaderContext)
            async throws
        {}
        func saveDisplayState(_ state: PostDisplayState, of postID: String, in context: ReaderContext) async throws {}
        @concurrent func follow(_ timeline: PublicTimeline, in context: ReaderContext) async throws {}
        @concurrent func loadOlder(_ timeline: PublicTimeline, in context: ReaderContext) async throws {}
        @concurrent func refreshThread(of postID: String, in context: ReaderContext) async throws {}
        func forget(_ context: ReaderContext) async throws {}
        func prune() async throws {}
        func prune(keeping kept: Set<String>, in context: ReaderContext) async throws {}
    }
#endif

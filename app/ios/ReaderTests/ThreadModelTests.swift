import AppData
import Domain
import Features
import Foundation
import Testing

/// The screen of a post's thread: it shows what the store holds of the post at once, reads the thread through the
/// sync, says when the post is gone, holds a retry back until the `Retry-After` of a 429 has passed, and keeps the
/// content warnings and media the reader opened.
@MainActor
struct ThreadModelTests {
    static let context = ReaderContext(origin: URL(string: "https://my.example")!)

    static func model(
        _ posts: StubPostSource,
        timeline: StubTimelineSource = StubTimelineSource(),
        store: TimelineStore? = nil,
        of id: String = "f"
    ) throws -> ThreadModel {
        ThreadModel(
            postID: id,
            context: context,
            sync: TimelineSync(store: try store ?? TimelineStore.inMemory(), source: timeline, postSource: posts)
        )
    }

    @Test func runningShowsThePostAndItsReplies() async throws {
        let model = try Self.model(StubPostSource(threads: ["f": ["r1", "r2"]]))
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.wasLoaded && model.status == .idle })
        #expect(model.items.map(\.id) == ["f", "r1", "r2"])
        #expect(model.focus?.id == "f")
        #expect(model.focus?.entry.role == .focus)
        #expect(model.items.dropFirst().allSatisfy { $0.entry.role == .descendant && $0.entry.depth == 1 })
        #expect(!model.isGone)
    }

    /// A post read on a timeline shows before the thread answers, and is refreshing until it does.
    @Test func thePostOfTheTimelineShowsBeforeTheThreadAnswers() async throws {
        let store = try TimelineStore.inMemory()
        let timeline = StubTimelineSource(list: ["f"])
        try await TimelineSync(store: store, source: timeline).refresh(.local, in: Self.context)
        let posts = StubPostSource(threads: ["f": ["r1"]])
        posts.isHeld = true
        let model = try Self.model(posts, timeline: timeline, store: store)
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.items.map(\.id) == ["f"] })
        #expect(await eventually { model.status == .refreshing })
        #expect(!model.wasLoaded)

        posts.release()
        #expect(await eventually { model.items.map(\.id) == ["f", "r1"] && model.status == .idle })
        #expect(model.wasLoaded)
    }

    /// A conversation stays at the thread the reader has open while the messages that arrive belong to it.
    @Test func aThreadTakesTheAnswersToItsPostAndToThoseBelow() async throws {
        let model = try Self.model(StubPostSource(threads: ["f": ["r1"]]))
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(model.takes(StubPostSource.post("new", replyingTo: "f")))
        #expect(!model.takes(StubPostSource.post("new", replyingTo: "r1")))
        #expect(await eventually { model.wasLoaded })
        #expect(model.takes(StubPostSource.post("new", replyingTo: "r1")))
        #expect(!model.takes(StubPostSource.post("new", replyingTo: "elsewhere")))
        #expect(!model.takes(StubPostSource.post("new")))
    }

    @Test func aRefreshShowsTheRepliesThatCameSince() async throws {
        let posts = StubPostSource(threads: ["f": ["r1"]])
        let model = try Self.model(posts)
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(await eventually { model.items.map(\.id) == ["f", "r1"] })
        posts.threads["f"] = ["r1", "r2"]

        await model.refresh()

        #expect(await eventually { model.items.map(\.id) == ["f", "r1", "r2"] })
        #expect(model.status == .idle)
    }

    /// No stream delivers replies: a thread shown again is read again, over what the store shows meanwhile.
    @Test func aThreadShownAgainIsReadAgain() async throws {
        let posts = StubPostSource(threads: ["f": ["r1"]])
        let model = try Self.model(posts)
        let first = Task { await model.run() }
        #expect(await eventually { model.items.map(\.id) == ["f", "r1"] && model.status == .idle })
        first.cancel()
        await first.value
        posts.threads["f"] = ["r1", "r2"]

        let second = Task { await model.run() }
        defer { second.cancel() }

        #expect(await eventually { model.items.map(\.id) == ["f", "r1", "r2"] })
    }

    @Test func leavingDuringTheFirstLoadStillShowsTheThreadLater() async throws {
        let posts = StubPostSource(threads: ["f": ["r1"]])
        posts.isHeld = true
        let model = try Self.model(posts)
        let first = Task { await model.run() }
        #expect(await eventually { posts.requests > 0 })
        first.cancel()
        posts.release()
        await first.value

        let second = Task { await model.run() }
        defer { second.cancel() }

        #expect(await eventually { model.items.map(\.id) == ["f", "r1"] && model.status == .idle })
    }

    @Test func aPostThatIsGoneSaysSo() async throws {
        let model = try Self.model(StubPostSource())
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.isGone })
        #expect(model.focus == nil)
    }

    @Test func aTooManyRequestsFailureHoldsTheRefreshUntilRetryAfter() async throws {
        let posts = StubPostSource(
            threads: ["f": []],
            failures: [.rateLimited(retryAfter: 30), .rateLimited(retryAfter: 30)]
        )
        let model = try Self.model(posts)
        let before = Date()

        await model.refresh()

        guard case .failed(let error, let retryAt) = model.status else {
            Issue.record("the status is \(model.status), not failed")
            return
        }
        #expect(error == .rateLimited(retryAfter: 30))
        let at = try #require(retryAt, "a 429 with Retry-After gave no time to retry at")
        #expect(at >= before.addingTimeInterval(29) && at <= Date().addingTimeInterval(31), "retry at \(at)")
        #expect(!model.isGone)
        let asked = posts.requests

        await model.refresh()

        #expect(posts.requests == asked, "the thread was asked again before Retry-After passed")
    }

    @Test func anUnreachableServerFailsAndCanBeRefreshedAtOnce() async throws {
        let posts = StubPostSource(threads: ["f": ["r1"]], failures: [.unreachable, .unreachable])
        let model = try Self.model(posts)

        await model.refresh()
        #expect(model.status == .failed(.unreachable, retryAt: nil))

        await model.refresh()
        #expect(model.status == .idle)
        // The model shows the store while it runs.
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(await eventually { model.items.map(\.id) == ["f", "r1"] })
    }

    @Test func theReaderOpensAndClosesAContentWarningAndMedia() async throws {
        let model = try Self.model(StubPostSource(threads: ["f": ["r1"]]))

        model.toggleContentWarning(of: "r1")
        model.toggleMedia(of: "f")
        #expect(model.openedContentWarnings == ["r1"])
        #expect(model.shownMedia == ["f"])

        model.toggleContentWarning(of: "r1")
        model.toggleMedia(of: "f")
        #expect(model.openedContentWarnings.isEmpty)
        #expect(model.shownMedia.isEmpty)
    }

    /// A thread's screen is kept per server and post, so that going back to it keeps what the reader opened.
    @Test func theSessionKeepsOneModelPerPost() throws {
        let suite = DefaultsSuite()
        let session = ReaderSession(
            instanceLookup: StubLookup(answers: []),
            sync: TimelineSync(
                store: try TimelineStore.inMemory(),
                source: StubTimelineSource(),
                postSource: StubPostSource()
            ),
            serverStore: ChosenServerStore(suiteName: suite.name)
        )
        session.choose(
            ServerAddress(parsing: "my.example")!,
            instance: Instance(
                name: "My Example",
                timelines: InstanceTimelines(local: .everyone, federated: .off),
                isSingleUser: false
            )
        )

        let first = session.threadModel(of: "f")
        first?.toggleContentWarning(of: "f")

        #expect(first != nil)
        #expect(session.threadModel(of: "f") === first)
        #expect(session.threadModel(of: "f")?.openedContentWarnings == ["f"])
        #expect(session.threadModel(of: "g") !== first)
    }
}

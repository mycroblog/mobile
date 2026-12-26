import AppData
import Domain
import Features
import Foundation
import Testing

/// The screen of a public timeline: it shows the store's posts, refreshes and pages older ones through the sync, and
/// shows a failure with retry, holding the retry back until the `Retry-After` of a 429 has passed.
@MainActor
struct TimelineModelTests {
    static let context = ReaderContext(origin: URL(string: "https://my.example")!)

    static func model(_ source: StubTimelineSource, onUnavailable: @escaping () -> Void = {}) throws -> TimelineModel {
        TimelineModel(
            timeline: .local,
            context: context,
            sync: TimelineSync(store: try TimelineStore.inMemory(), source: source),
            onUnavailable: onUnavailable
        )
    }

    @Test func runningShowsTheNewestPosts() async throws {
        let model = try Self.model(StubTimelineSource(list: postIDs(100), pageSize: 2))
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { !model.items.isEmpty && model.status == .idle })
        #expect(model.items.map(\.id) == Array(postIDs(100).prefix(model.items.count)))
        #expect(model.hasOlder)
        #expect(model.wasLoaded)
    }

    @Test func anOlderPageFollowsTheLastPost() async throws {
        let source = StubTimelineSource(list: postIDs(100), pageSize: 2)
        let model = try Self.model(source)
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(await eventually { !model.items.isEmpty && model.status == .idle })
        let shown = model.items.map(\.id)
        let last = try #require(shown.last)

        await model.loadOlder()

        #expect(source.cursors.last == .some("after:\(last)"))
        #expect(await eventually { model.items.map(\.id) == Array(postIDs(100).prefix(shown.count + 2)) })
    }

    /// The screen can be behind the store when the pull ends, or have left it.
    @Test func aPullGivesThePostsItRead() async throws {
        let model = try Self.model(StubTimelineSource(list: ["p2", "p1"]))

        let read = await model.pull()

        #expect(read.map(\.id) == ["p2", "p1"])
        #expect(model.items.isEmpty)
    }

    @Test func aTooManyRequestsFailureHoldsTheRetryUntilRetryAfter() async throws {
        let source = StubTimelineSource(list: ["p1"], failures: [.rateLimited(retryAfter: 30)])
        let model = try Self.model(source)
        let before = Date()

        await model.refresh()

        guard case .failed(let error, let retryAt) = model.status else {
            Issue.record("the status is \(model.status), not failed")
            return
        }
        #expect(error == .rateLimited(retryAfter: 30))
        let at = try #require(retryAt, "a 429 with Retry-After gave no time to retry at")
        #expect(at >= before.addingTimeInterval(29) && at <= Date().addingTimeInterval(31), "retry at \(at)")
        #expect(!model.canRefresh)

        await model.retry()
        await model.refresh()
        #expect(source.cursors.count == 1, "the timeline was asked again before Retry-After passed")
    }

    @Test func aTooManyRequestsFailureWithoutRetryAfterCanBeRetriedAtOnce() async throws {
        let source = StubTimelineSource(list: ["p1"], failures: [.rateLimited(retryAfter: nil)])
        let model = try Self.model(source)
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.status == .failed(.rateLimited(retryAfter: nil), retryAt: nil) })
        #expect(model.canRefresh)

        await model.retry()

        #expect(source.cursors.count == 2)
        #expect(model.status == .idle)
        #expect(await eventually { model.items.map(\.id) == ["p1"] })
    }

    @Test func anUnreachableServerFailsAndRetriesAtOnce() async throws {
        let source = StubTimelineSource(list: ["p1"], failures: [.unreachable])
        let model = try Self.model(source)
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.status == .failed(.unreachable, retryAt: nil) })

        await model.retry()
        #expect(model.status == .idle)
        #expect(await eventually { model.items.map(\.id) == ["p1"] })
    }

    @Test func notFoundSaysTheTimelineIsUnavailable() async throws {
        var unavailable = 0
        let model = try Self.model(StubTimelineSource(failures: [.notFound])) { unavailable += 1 }

        await model.refresh()

        #expect(unavailable == 1)
    }

    /// Leaving the screen before the first answer must not leave the timeline loading for ever.
    @Test func leavingDuringTheFirstLoadStillShowsThePostsLater() async throws {
        let source = StubTimelineSource(list: ["p1"])
        source.isHeld = true
        let model = try Self.model(source)
        let first = Task { await model.run() }
        #expect(await eventually { model.status == .refreshing && source.cursors.count == 1 })
        first.cancel()
        source.release()
        await first.value

        let second = Task { await model.run() }
        defer { second.cancel() }

        #expect(await eventually { model.items.map(\.id) == ["p1"] && model.status == .idle })
    }

    /// Nothing streams a timeline read without an account, but coming back to it at once asks for nothing.
    @Test func aCurrentTimelineIsNotReadAgainWhenItIsShown() async throws {
        let source = StubTimelineSource(list: ["p1"])
        let model = try Self.model(source)
        await model.refreshIfStale()
        await model.refreshIfStale()
        #expect(source.cursors.count == 1)
    }

    /// The end of the list has its own failure, and a refresh that is running does not stop it.
    @Test func anOlderPageFailsAndIsTriedAgainApartFromTheNewestPosts() async throws {
        let source = StubTimelineSource(list: postIDs(6), pageSize: 2)
        let model = try Self.model(source)
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(await eventually { model.items.count == 2 && model.status == .idle })

        source.fail(with: .unreachable)
        await model.loadOlder()
        #expect(model.older == .failed(.unreachable, retryAt: nil))
        #expect(model.status == .idle)
        #expect(model.canRefresh)

        await model.loadOlder()
        #expect(model.older == .idle)
        #expect(model.olderPages == 1)
        #expect(await eventually { model.items.count == 4 })

        source.isHeld = true
        let refresh = Task { await model.refresh() }
        #expect(await eventually { model.status == .refreshing })
        let older = Task { await model.loadOlder() }
        #expect(await eventually { model.older == .loading })
        source.release()
        await refresh.value
        await older.value
        #expect(await eventually { model.items.count == 6 })
    }

    @Test func anEmptyTimelineIsLoadedWithNoPosts() async throws {
        let model = try Self.model(StubTimelineSource())
        let running = Task { await model.run() }
        defer { running.cancel() }

        #expect(await eventually { model.wasLoaded })
        #expect(model.items.isEmpty)
        #expect(!model.hasOlder)
    }
}

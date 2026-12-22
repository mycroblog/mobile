import Domain
import Foundation
import Synchronization
import Testing

@testable import AppData

struct SocialQueueTests {
    private let file = URL.temporaryDirectory.appending(component: UUID().uuidString)
    private let follow = PendingSocialAction.follow("alice", enabled: true)

    @Test(.timeLimit(.minutes(1))) func aLateResponseDoesNotEraseTheOppositeRequest() async throws {
        defer { try? FileManager.default.removeItem(at: file) }
        let began = AsyncStream<Void>.makeStream()
        let release = AsyncStream<Void>.makeStream()
        let requests = Mutex([PendingSocialAction]())
        let queue = SocialQueue(file: file) { row in
            requests.withLock { $0.append(row.action) }
            if row.action == follow {
                began.continuation.finish()
                for await _ in release.stream {}
                throw TimelineLoadError.unreachable
            }
        }
        try await queue.enqueue(follow)
        for await _ in began.stream {}
        let unfollow = PendingSocialAction.follow("alice", enabled: false)
        try await queue.enqueue(unfollow)
        let replacement = await queue.observe().first { _ in true }
        #expect(replacement?.map(\.action) == [unfollow])
        release.continuation.finish()
        _ = await queue.observe().first { $0.isEmpty }
        #expect(requests.withLock { $0 } == [follow, unfollow])
        await queue.forget()
    }

    @Test(.timeLimit(.minutes(1))) func aSlowRequestHoldsBackNoOtherAccount() async throws {
        defer { try? FileManager.default.removeItem(at: file) }
        let began = AsyncStream<Void>.makeStream()
        let release = AsyncStream<Void>.makeStream()
        let other = AsyncStream<Void>.makeStream()
        let queue = SocialQueue(file: file) { row in
            guard row.action == follow else { return other.continuation.finish() }
            began.continuation.finish()
            for await _ in release.stream {}
        }
        try await queue.enqueue(follow)
        for await _ in began.stream {}
        try await queue.enqueue(.follow("bob", enabled: true))
        for await _ in other.stream {}
        let left = await queue.observe().first { $0.count == 1 && $0.first?.action == follow }
        #expect(left != nil)
        release.continuation.finish()
        _ = await queue.observe().first { $0.isEmpty }
        await queue.forget()
    }

    @Test(.timeLimit(.minutes(1))) func relaunchReplaysTheSameKeyAfterTheRetryDelay() async throws {
        defer { try? FileManager.default.removeItem(at: file) }
        let date = Date(timeIntervalSince1970: 100)
        let first = SocialQueue(
            file: file, now: { date },
            deliver: { _ in
                throw TimelineLoadError.rateLimited(retryAfter: 120)
            })
        try await first.enqueue(follow)
        let pending = await first.observe().first { $0.first?.retryAt == date.addingTimeInterval(120) }
        let row = try #require(pending?.first)
        let requests = Mutex([UUID]())
        let reopened = SocialQueue(
            file: file, now: { date.addingTimeInterval(121) },
            deliver: { item in
                requests.withLock { $0.append(item.id) }
            })
        await reopened.resume()
        _ = await reopened.observe().first { $0.isEmpty }
        #expect(requests.withLock { $0 } == [row.id])
        await first.forget()
    }

    @Test(.timeLimit(.minutes(1))) func expiryNeedsExplicitRetryAndRefusalCanBeDiscarded() async throws {
        defer { try? FileManager.default.removeItem(at: file) }
        let old = PendingSocialItem(action: follow, now: .now.addingTimeInterval(-86401))
        try JSONEncoder().encode([old]).write(to: file)
        let requests = Mutex([UUID]())
        let queue = SocialQueue(file: file) { item in
            requests.withLock { $0.append(item.id) }
            throw TimelineLoadError.problem(title: "Refused", status: 403)
        }
        _ = await queue.observe().first { $0.first?.failed == true }
        #expect(requests.withLock { $0.isEmpty })
        try await queue.retry(old.id)
        let rows = await queue.observe().first { $0.first?.reason == "Refused" }
        let retry = try #require(rows?.first)
        #expect(retry.id != old.id)
        #expect(requests.withLock { $0 } == [retry.id])
        try await queue.discard(retry.id)
        let empty = await queue.observe().first { _ in true }
        #expect(empty?.isEmpty == true)
        await queue.forget()
        #expect(!FileManager.default.fileExists(atPath: file.path))
        await #expect(throws: CancellationError.self) { try await queue.enqueue(follow) }
    }
}

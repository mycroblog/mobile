import API
import AppData
import Domain
import Foundation
import XCTest

/// The sync and the store read a post with replies and its thread from a local my, which `task ios:test` starts and
/// names in MY_URL, as the same records the local timeline shows.
final class ThreadIntegrationTests: XCTestCase {
    var context: ReaderContext!
    var store: TimelineStore!
    var sync: TimelineSync!

    override func setUp() async throws {
        context = ReaderContext(origin: try LocalMy.origin())
        store = try TimelineStore.inMemory()
        sync = TimelineSync(store: store, source: RemoteTimelineSource())
    }

    func testAPostWithRepliesShowsItsThread() async throws {
        try await sync.refresh(.local, in: context)
        let timeline = try await store.snapshot(of: .local, in: context)
        let item = try XCTUnwrap(
            timeline.items.first { $0.post.counts.replies > 0 },
            "no post of the local timeline of the local my has replies"
        )
        let expected = try await APIClient(origin: LocalMy.origin()).context(of: item.post.id)

        try await sync.refreshThread(of: item.post.id, in: context)

        let thread = try await store.thread(of: item.post.id, in: context)
        XCTAssertTrue(thread.wasLoaded)
        XCTAssertFalse(thread.isGone)
        XCTAssertEqual(thread.items.map(\.id), expected.ancestorIDs + [item.post.id] + expected.descendantIDs)
        XCTAssertEqual(thread.items.first { $0.id == item.post.id }?.entry.role, .focus)
        XCTAssertEqual(
            thread.items.filter { $0.entry.role == .descendant && $0.entry.depth == 1 }.count,
            item.post.counts.replies
        )
        XCTAssertTrue(thread.items.contains { $0.entry.depth > 1 }, "the seed's replies to a reply are not deeper")
        for reply in thread.items {
            XCTAssertFalse(reply.author.displayName.isEmpty, "the author of \(reply.id) has no name")
        }
        XCTAssertEqual(thread.items.first { $0.id == item.post.id }?.post, item.post)
    }

    func testAPostThatDoesNotExistIsGone() async throws {
        let missing = "01890a5d-ac96-774b-bcce-b30209979999"

        do {
            try await sync.refreshThread(of: missing, in: context)
            XCTFail("a post that does not exist was read")
        } catch let error as TimelineLoadError {
            XCTAssertEqual(error, .notFound)
        }

        let thread = try await store.thread(of: missing, in: context)
        XCTAssertTrue(thread.isGone)
    }
}

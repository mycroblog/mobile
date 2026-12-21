import Domain
import Foundation
import Testing

@testable import API

struct ShareInboxTests {
    private let directory = URL.temporaryDirectory.appending(component: UUID().uuidString)
    private let context = ReaderContext(origin: URL(string: "https://example.invalid")!, accountID: "one")

    @Test func copiesOutliveProviderCallbacksAndCompletionsCanArriveOutOfOrder() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let inbox = ShareInbox(directory: directory, appGroup: nil)
        let delivery = ShareDelivery(inbox: inbox)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let provider = directory.appending(component: "input.jpg")
        try Data([0, 1, 2]).write(to: provider)
        var draft = PostDraft()
        draft.text = "A link https://example.org"
        draft.media = try (0..<2).map { _ in try delivery.stage(provider, mimeType: "image/jpeg") }
        try FileManager.default.removeItem(at: provider)
        let share = SharedPost(context: context, draft: draft)
        try inbox.submit(share)
        delivery.stop()
        let reopened = ShareInbox(directory: directory, appGroup: nil)
        let pending = try #require(reopened.pending().first)
        #expect(pending.draft == draft)
        #expect(pending.context == context)
        #expect(ShareInbox.key(for: share.sessionIdentifier) == share.key)
        #expect(ShareInbox.key(for: share.sessionIdentifier + "/unexpected") == nil)
        try reopened.completed(share.uploadKey(1), mediaID: "second")
        #expect(reopened.uploaded(pending).isEmpty)
        try reopened.completed(share.uploadKey(0), mediaID: "first")
        #expect(reopened.uploaded(pending) == ["first", "second"])
        reopened.remove(pending)
        #expect(try FileManager.default.contentsOfDirectory(atPath: directory.path(percentEncoded: false)).isEmpty)
    }

    @Test func missingFilesAndAnonymousInputCannotBecomePendingShares() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let inbox = ShareInbox(directory: directory, appGroup: nil)
        var draft = PostDraft()
        draft.text = "Text"
        let anonymous = ReaderContext(origin: context.origin)
        #expect(throws: (any Error).self) { try inbox.submit(SharedPost(context: anonymous, draft: draft)) }
        draft.media = [DraftMedia(id: UUID().uuidString, name: "missing.jpg", mimeType: "image/jpeg")]
        #expect(throws: (any Error).self) { try inbox.submit(SharedPost(context: context, draft: draft)) }
        #expect(inbox.pending().isEmpty)
    }
}

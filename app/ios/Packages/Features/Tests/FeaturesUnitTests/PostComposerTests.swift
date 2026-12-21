import Domain
import Foundation
import Synchronization
import Testing

@testable import Features

@MainActor
struct PostComposerTests {
    let author = SignedInAccount(
        origin: URL(string: "https://example.org")!, accountID: "alice", username: "alice", displayName: "Alice")

    @Test func editsPersistImmediatelyForOnlyTheWritingAccount() throws {
        let outbox = RecordingOutbox()
        let model = PostComposer(account: author, outbox: outbox, draft: PostDraft()) {}
        #expect(!model.canSend)
        model.draft.text = "First line"
        #expect(outbox.draft(replyTo: nil, in: author.context)?.text == "First line")
        model.draft.text += "\nSecond line"
        model.draft.spoilerText = "Spoilers"
        model.draft.language = "en"
        model.draft.visibility = .private
        model.draft.media.append(DraftMedia(id: "file", name: "one.png", mimeType: "image/png"))
        model.draft.media[0].description = "Blue sky"
        model.draft.sensitive = true

        var other = author
        other.accountID = "bob"
        #expect(outbox.draft(replyTo: nil, in: other.context) == nil)
        let saved = try #require(outbox.draft(replyTo: nil, in: author.context))
        let restored = PostComposer(account: author, outbox: outbox, draft: saved) {}
        #expect(restored.draft == model.draft)
        #expect(restored.canSend)
        restored.send()
        restored.send()
        #expect(restored.isFinished)
        #expect(outbox.sent.withLock { $0 } == [saved])
    }

    @Test func aFailedWriteKeepsTheEditorOpen() {
        let outbox = RecordingOutbox()
        let model = PostComposer(account: author, outbox: outbox, draft: PostDraft()) {}
        outbox.failing.withLock { $0 = true }
        model.draft.text = "Keep me"
        #expect(model.hasUnsavedChanges)
        #expect(!model.canSend)
        outbox.failing.withLock { $0 = false }
        model.save()
        #expect(model.canSend)
        outbox.failing.withLock { $0 = true }
        model.send()
        #expect(model.errorMessage != nil)
        #expect(!model.isFinished)
        #expect(outbox.draft(replyTo: nil, in: author.context)?.text == "Keep me")
    }

    @Test(arguments: PostVisibility.allCases)
    func aReplyTargetsTheBoostedPostAndKeepsItsAudience(_ visibility: PostVisibility) {
        let account = Account(id: "bob", displayName: [], handle: "@bob", avatar: nil)
        let post = Post(id: "original", accountID: account.id, visibility: visibility, createdAt: .now, content: [])
        let item = TimelineItem(id: "boost", post: post, author: account)
        let draft = PostComposer.newDraft(replyingTo: item, as: author)
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: draft) {}
        #expect(draft.replyTo == "original")
        #expect(draft.visibility == visibility)
        #expect(model.visibilities.contains(visibility))
        if visibility != .public { #expect(!model.visibilities.contains(.public)) }
        if visibility == .direct {
            #expect(model.visibilities == [.direct])
            #expect(draft.text == "@bob ")
        }
    }
}

private final class RecordingOutbox: PostOutbox {
    let failing = Mutex(false)
    let sent = Mutex<[PostDraft]>([])
    private let saved = Mutex<[ReaderContext: PostDraft]>([:])

    func draft(replyTo: String?, in context: ReaderContext) -> PostDraft? {
        saved.withLock { $0[context]?.replyTo == replyTo ? $0[context] : nil }
    }

    func save(_ draft: PostDraft, in context: ReaderContext) throws {
        if failing.withLock({ $0 }) { throw CocoaError(.fileWriteOutOfSpace) }
        saved.withLock { $0[context] = draft }
    }

    func send(_ draft: PostDraft, in context: ReaderContext) throws {
        try save(draft, in: context)
        sent.withLock { $0.append(draft) }
    }

    func retry(_ id: String, in context: ReaderContext) {}
    func discard(_ id: String, in context: ReaderContext) {}
    func hasWork(in context: ReaderContext) -> Bool { false }

    @concurrent func stage(_ url: URL, mimeType: String, in context: ReaderContext) async throws -> DraftMedia {
        throw CocoaError(.fileReadUnknown)
    }

    func observe(in context: ReaderContext) -> AsyncThrowingStream<[QueuedPost], any Error> {
        AsyncThrowingStream { $0.finish() }
    }
}

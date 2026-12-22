import API
import Domain
import Foundation
import Testing

@testable import AppData

struct PostingTests {
    private let directory = URL.temporaryDirectory.appending(component: UUID().uuidString)
    private let account = SignedInAccount(
        origin: ReaderContext.test.origin, accountID: "author", username: "author", displayName: "Author")

    private func open() throws -> PostingStore {
        try PostingStore(directory: directory) { context in account.context == context ? account : nil }
    }

    @Test func relaunchKeepsDraftAndQueueSeparateAndRetryUsesANewKey() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        var draft = PostDraft(replyTo: "parent")
        draft.visibility = .private
        draft.text = "First version"
        draft.language = "en"
        let context = account.context
        do {
            let store = try open()
            try #require(try store.save(draft, in: context, sending: false) == nil)
            draft.text = "Last version"
            try #require(try store.save(draft, in: context, sending: false) == nil)
        }
        let key: String
        do {
            let store = try open()
            let saved = try store.writer.read { try StoredPost.read($0).first }
            #expect(saved?.draft == draft)
            key = try #require(try store.save(draft, in: context, sending: true))
            #expect(throws: (any Error).self) { try store.save(draft, in: context, sending: false) }
            try store.update(key) { $0.failed(TimelineLoadError.unreachable, now: .now) }
        }
        let store = try open()
        let pending = try store.writer.read { try StoredPost.read($0).first }
        #expect(pending?.key == key)
        #expect(pending?.isUnsent == false)
        #expect(pending?.nextAttempt != nil)
        try store.update(key) { $0.failed(TimelineLoadError.problem(title: "Rejected", status: 422), now: .now) }
        let refused = try store.writer.read { try StoredPost.read($0).first }
        #expect(refused?.isUnsent == true)
        #expect(refused?.reason == "Rejected")
        let newKey = try #require(try store.retry(draft.id, in: context))
        #expect(newKey != key)
        try store.update(key) { $0.isUnsent = true }
        let retried = try store.writer.read { try StoredPost.read($0).first }
        #expect(retried?.isUnsent == false)
        #expect(retried?.key == newKey)
        #expect(retried?.draft == draft)
    }

    @Test func aRefusedPostWithoutALanguageTakesOneWhenItIsSentAgain() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        for (delivery, language) in [(nil, LanguageNames.forNewPosts(nil)), (.save, "und")]
            as [(DraftDelivery?, String)]
        {
            var draft = PostDraft()
            draft.separateDraft = true
            draft.text = "Again"
            draft.language = "und"
            draft.delivery = delivery
            let key = try #require(try store.save(draft, in: account.context, sending: true))
            try store.update(key) { $0.failed(TimelineLoadError.problem(title: "Rejected", status: 422), now: .now) }
            let again = try #require(try store.retry(draft.id, in: account.context))
            let sent = try store.writer.read { try StoredPost.read($0, where: "sendKey = ?", [again]).first }
            #expect(sent?.draft.language == language)
        }
    }

    @Test func aRejectedSendBecomesAnIndependentDraftWithItsMedia() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        var original = PostDraft()
        original.text = "Revise"
        let file = DraftMedia(id: "file", name: "image", mimeType: "image/png")
        try store.register(file, in: account.context)
        original.media = [file]
        let key = try #require(try store.save(original, in: account.context, sending: true))
        #expect(throws: (any Error).self) { try store.recover(original.id, in: account.context) }
        try store.update(key) { $0.failed(TimelineLoadError.problem(title: "Rejected", status: 422), now: .now) }
        let different = PostDraft()
        _ = try store.save(different, in: account.context, sending: false)
        let wrong = ReaderContext(origin: account.origin, accountID: "someone-else")
        #expect(throws: (any Error).self) { try store.recover(original.id, in: wrong) }
        var repaired = try store.recover(original.id, in: account.context)
        #expect(repaired.storageTarget != different.storageTarget)
        #expect(repaired.media == [file])
        repaired.text = "Revised"
        let next = try #require(try store.save(repaired, in: account.context, sending: true))
        #expect(next != key)
        #expect(try store.writer.read { try StoredPost.read($0).count } == 2)
    }

    @Test func aMessageAndAPublicDraftSurviveTogether() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let publicDraft = PostDraft()
        var message = PostDraft()
        message.replyVisibility = .direct
        message.visibility = .direct
        message.text = "@bob hello"
        do {
            let store = try open()
            _ = try store.save(publicDraft, in: account.context, sending: false)
            _ = try store.save(message, in: account.context, sending: false)
        }
        let drafts = try open().writer.read { try StoredPost.read($0).map(\.draft) }
        #expect(Set(drafts) == [publicDraft, message])
    }

    @Test func savedDraftCheckpointSurvivesRetryAndOtherDocumentsRemainEditable() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        let context = account.context
        var draft = PostDraft()
        draft.delivery = .schedule(.now.addingTimeInterval(3600))
        let key = try #require(try store.save(draft, in: context, sending: true))
        try store.update(key) {
            $0.savedServerID = "saved"
            $0.failed(TimelineLoadError.problem(title: "Invalid date", status: 422), now: .now)
        }
        var quote = PostDraft()
        quote.quoteID = "saved"
        var remote = PostDraft()
        remote.serverID = "saved"
        _ = try store.save(quote, in: context, sending: false)
        _ = try store.save(remote, in: context, sending: false)
        _ = try store.save(PostDraft(), in: context, sending: false)
        let reopened = try open()
        let next = try #require(try reopened.retry(draft.id, in: context))
        let posts = try reopened.writer.read { try StoredPost.read($0) }
        #expect(posts.count == 4)
        #expect(posts.first { $0.key == next }?.savedServerID == "saved")
    }

    @Test func rateLimitDoesNotExtendTheIdempotencyWindow() {
        let now = Date(timeIntervalSince1970: 100)
        var post = StoredPost(context: account.context, draft: PostDraft())
        post.enqueue(now: now)
        post.failed(TimelineLoadError.rateLimited(retryAfter: 90), now: now)
        #expect(post.nextAttempt == now.addingTimeInterval(90))
        #expect(!post.expired(at: now.addingTimeInterval(86399)))
        #expect(post.expired(at: now.addingTimeInterval(86400)))
    }

    /// The server may have taken a post that was stopped, so it goes on with the same key while the key is good.
    @Test func aCanceledPostKeepsItsKeyWhenItGoesOn() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        var draft = PostDraft()
        draft.text = "Stop"
        let key = try #require(try store.save(draft, in: account.context, sending: true))
        #expect(try store.cancel(draft.id, in: account.context) == key)
        let stopped = try store.writer.read { try StoredPost.read($0).first }
        #expect(stopped?.isUnsent == true)
        #expect(stopped?.failure == .canceled)
        #expect(try store.cancel(draft.id, in: account.context) == nil)
        #expect(try store.retry(draft.id, in: account.context) == key)
        let resumed = try store.writer.read { try StoredPost.read($0).first }
        #expect(resumed?.isUnsent == false)
        #expect(resumed?.failure == nil)
    }

    @Test func aFailureKeepsItsKindAndTheDecisionToAppeal() {
        func outcome(of error: any Error, replyTo: String? = nil) -> StoredPost {
            var post = StoredPost(context: account.context, draft: PostDraft(replyTo: replyTo))
            post.enqueue(now: .now)
            post.failed(error, now: .now)
            return post
        }
        let refused = outcome(of: PostRejection(text: "Against the rules", decisionID: "decision"))
        #expect(refused.failure == .refused)
        #expect(refused.reason == "Against the rules")
        #expect(refused.decisionID == "decision")
        #expect(outcome(of: TimelineLoadError.notFound, replyTo: "parent").failure == .targetGone)
        #expect(outcome(of: AttachmentProblem.missing).failure == .missingFile)
        #expect(outcome(of: AttachmentProblem.failed).failure == .media)
        #expect(outcome(of: TimelineLoadError.invalidAnswer).failure == .unconfirmed)
        let offline = outcome(of: TimelineLoadError.unreachable)
        #expect(offline.failure == nil)
        #expect(!offline.isUnsent)
    }

    @Test func progressCountsTheAttachmentsAndTheOneOnItsWay() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        var draft = PostDraft()
        draft.media = ["one", "two"].map { DraftMedia(id: $0, name: $0, mimeType: "image/png") }
        var post = StoredPost(context: account.context, draft: draft)
        #expect(post.presentation(transfer: 0).progress == nil)
        post.enqueue(now: .now)
        post.uploaded = ["first"]
        #expect(post.presentation(transfer: 0.5).progress == 0.75)
        post.uploaded.append("second")
        #expect(post.presentation(transfer: 0).progress == nil)
        let progress = UploadProgress()
        progress.report(0.4, of: "key")
        progress.report(0.401, of: "key")
        #expect(progress.fraction(of: "key") == 0.4)
        progress.report(0, of: "key")
        #expect(progress.fraction(of: "key") == 0)
    }

    @Test func uploadResultReachesTheSenderEvenIfItArrivedBeforeObservation() async throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        let media = DraftMedia(id: UUID().uuidString, name: "movie.mp4", mimeType: "video/mp4")
        try store.register(media, in: account.context)
        var draft = PostDraft()
        draft.media = [media]
        let key = try #require(try store.save(draft, in: account.context, sending: true))
        let initial = try await store.writer.read { try StoredPost.read($0).first }
        let waiting = try #require(initial)
        #expect(waiting.uploadKey == key + ".0")
        try store.update(key) { $0.uploaded.append("movie-id") }
        let start = ContinuousClock.now
        try await store.waitForUpload(waiting, until: Date.now.addingTimeInterval(10))
        #expect(start.duration(to: .now) < .seconds(8))
        var values = store.observe(in: account.context).makeAsyncIterator()
        let current = try await values.next()
        #expect(current?.first?.draft == draft)
        _ = try store.remove(in: account.context)
        #expect(try await values.next() == [])
    }

    @Test func stagedBodyIsStableAndBelongsToOneAccountUntilDiscarded() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = try open()
        let other = SignedInAccount(origin: account.origin, accountID: "other", username: "other", displayName: "Other")
        let media = DraftMedia(id: UUID().uuidString, name: "photo.png", mimeType: "image/png", description: "Dog")
        let source = directory.appending(component: "photo")
        try Data([1, 2, 3]).write(to: source)
        let file = store.file(media.id)
        try APIClient.stageUpload(media, from: source, to: file)
        let second = directory.appending(component: "second")
        try APIClient.stageUpload(media, from: source, to: second)
        #expect(try Data(contentsOf: file) == Data(contentsOf: second))
        let copy = directory.appending(component: "copy")
        try APIClient.unstageUpload(media, from: file, to: copy)
        #expect(try Data(contentsOf: copy) == Data([1, 2, 3]))
        try store.register(media, in: account.context)
        var draft = PostDraft()
        draft.media = [media]
        #expect(throws: (any Error).self) { try store.save(draft, in: other.context, sending: true) }
        let key = try #require(try store.save(draft, in: account.context, sending: true))
        try store.update(key) { $0.uploaded.append("media-id") }
        let saved = try store.writer.read { try StoredPost.read($0).first }
        #expect(saved?.uploaded == ["media-id"])
        #expect(saved?.uploadKey == nil)
        #expect(try store.remove(in: account.context) == [key])
        #expect(!FileManager.default.fileExists(atPath: file.path(percentEncoded: false)))
    }
}

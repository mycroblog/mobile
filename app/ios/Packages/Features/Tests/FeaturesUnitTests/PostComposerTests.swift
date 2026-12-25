import Domain
import Foundation
import Synchronization
import Testing

@testable import Features

@MainActor
struct PostComposerTests {
    let author = SignedInAccount(
        origin: URL(string: "https://example.org")!, accountID: "alice", username: "alice", displayName: "Alice")

    private var remote: TimelineItem {
        let account = Account(id: "bob", displayName: [], handle: "@bob@remote.example", avatar: nil)
        var post = Post(id: "original", accountID: account.id, visibility: .public, createdAt: .now, content: [])
        post.actions = PostActions(
            favourited: false, boosted: false, bookmarked: false, allowsBoost: true, allowsReply: true, mentions: [:])
        post.actions?.allowsQuote = true
        post.actions?.requiresQuoteApproval = true
        return TimelineItem(id: "boost", post: post, author: account)
    }

    @Test func timelineRoutesCarryTheOriginalAndKeepReplyAndQuoteDraftsSeparate() throws {
        var routes = [(PostDraft, TimelineItem?)]()
        let posting = Posting(
            account: author, outbox: RecordingOutbox(), share: { _ in }, browse: {},
            presentWithSource: {
                routes.append(($0, $1))
            })
        let item = remote
        posting.open(item, false)
        posting.openQuote(item)
        var blocked = item
        blocked.post.actions?.allowsQuote = false
        posting.openQuote(blocked)
        try #require(routes.count == 2)
        #expect(routes[0].1 == item)
        #expect(routes[0].0.replyTo == item.post.id)
        #expect(routes[1].1 == item)
        #expect(routes[1].0.quoteID == item.post.id)
        #expect(routes[0].0.storageTarget != routes[1].0.storageTarget)
    }

    /// The server counts code points, so an emoji of several of them takes several characters.
    @Test func theCounterCountsCodePoints() {
        var account = author
        account.postingDefaults = PostingDefaults(visibility: .public, limit: 10)
        let model = PostComposer(account: account, outbox: RecordingOutbox(), draft: PostDraft()) {}
        model.draft.text = "👨‍👩‍👧"
        #expect(model.remaining == 5)
        model.draft.spoilerText = "e\u{301}"
        #expect(model.remaining == 3)
        model.draft.text = "👨‍👩‍👧👨‍👩‍👧"
        #expect(model.remaining == -2)
        #expect(!model.canSend)
    }

    @Test func aDraftCanBeThrownAwayAndDoesNotComeBack() {
        let outbox = RecordingOutbox()
        var finished = false
        let model = PostComposer(account: author, outbox: outbox, draft: PostDraft()) { finished = true }
        #expect(!model.hasContent)
        model.draft.text = "@bob "
        #expect(!model.hasContent)
        model.draft.text = "@bob hello"
        #expect(model.hasContent)
        model.deleteDraft()
        #expect(model.isFinished)
        #expect(finished)
        model.draft.text = "Late change"
        #expect(outbox.draft(replyTo: nil, in: author.context) == nil)
    }

    @Test func addingMediaCanBeStopped() async {
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: PostDraft()) {}
        model.importMedia([
            {
                try await Task.sleep(for: .seconds(60))
                throw CocoaError(.fileReadUnknown)
            }
        ])
        for _ in 0..<100 where !model.isAddingMedia { await Task.yield() }
        #expect(model.isAddingMedia)
        #expect(!model.canAttach)
        model.cancelImport()
        #expect(!model.isAddingMedia)
        #expect(model.canAttach)
        for _ in 0..<20 { await Task.yield() }
        #expect(model.errorMessage == nil)
    }

    @Test func aCropKeepsTheFocalPointAndTheEdges() {
        #expect(FocalCrop.offset(length: 320, window: 160, focus: 0) == 0)
        #expect(FocalCrop.offset(length: 320, window: 160, focus: 0.25) == -40)
        #expect(FocalCrop.offset(length: 320, window: 160, focus: 1) == -80)
        #expect(FocalCrop.offset(length: 160, window: 160, focus: -1) == 0)
    }

    @Test func newDraftsStartWithTheLanguageOfTheDeviceUnlessTheAccountChoseOne() {
        let device = LanguageNames.forNewPosts(nil)
        let post = Post(id: "deleted", accountID: "alice", createdAt: .now, content: [])
        func drafts(as account: SignedInAccount, of language: String) -> [String] {
            var onBoard = remote.post
            onBoard.eventID = "event"
            let reply = TimelineItem(id: "board", post: onBoard, author: remote.author)
            let source = PostSource(text: "", warning: "", language: language)
            return [
                PostComposer.newDraft(replyingTo: nil, as: account).language,
                PostComposer.newDraft(replyingTo: reply, as: account).language,
                PostComposer.newMessage(as: account).language,
                PostComposer.redraft(post, source: source, as: account).language,
            ]
        }
        #expect(drafts(as: author, of: "und") == Array(repeating: device, count: 4))
        var account = author
        account.postingDefaults = PostingDefaults(visibility: .public, language: "und")
        #expect(drafts(as: account, of: "und") == Array(repeating: device, count: 4))
        account.postingDefaults = PostingDefaults(visibility: .public, language: "fr")
        #expect(drafts(as: account, of: "und") == Array(repeating: "fr", count: 4))
        #expect(drafts(as: account, of: "de") == ["fr", "fr", "fr", "de"])
    }

    @Test func aStoredDraftWithoutALanguageIsSentWithTheOneItShows() {
        let device = LanguageNames.forNewPosts(nil)
        for none in ["", "und"] {
            var draft = PostDraft()
            draft.text = "Kept"
            draft.language = none
            draft.serverID = "server"
            for (queue, sent) in [
                ({ $0.send() }, device), ({ $0.schedule(at: .distantFuture) }, device), ({ $0.saveOnServer() }, none),
            ] as [((PostComposer) -> Void, String)] {
                let outbox = RecordingOutbox()
                let model = PostComposer(account: author, outbox: outbox, draft: draft) {}
                #expect(model.language == device)
                // Opening it changed nothing that would have to be saved.
                #expect(model.draft == model.lastSaved)
                queue(model)
                #expect(outbox.sent.withLock { $0.map(\.language) } == [sent])
            }
            let outbox = RecordingOutbox()
            let model = PostComposer(account: author, outbox: outbox, draft: draft) {}
            model.language = "de"
            model.send()
            #expect(outbox.sent.withLock { $0.map(\.language) } == ["de"])
        }
    }

    @Test func anArticleWithoutALanguageKeepsNoneWhenItIsEdited() {
        var account = author
        account.postingDefaults = PostingDefaults(visibility: .public, language: "fr")
        var draft = PostDraft()
        draft.article = ArticleDraft(title: "Trip")
        draft.editingArticleID = "article"
        draft.text = "Text"
        draft.language = "und"
        let outbox = RecordingOutbox()
        let model = PostComposer(account: account, outbox: outbox, draft: draft) {}
        #expect(model.language.isEmpty)
        #expect(model.draft == draft)
        model.send()
        #expect(outbox.sent.withLock { $0.map(\.language) } == ["und"])
    }

    @Test func aTranslationFromAnUnknownLanguageNamesOnlyTheTarget() {
        #expect(PostTranslation(source: "und", target: "ja", provider: nil).title.hasPrefix("Translated to "))
        #expect(!PostTranslation(source: "en", target: "ja", provider: nil).title.hasPrefix("Translated to "))
    }

    @Test func postsCarryLanguagesWithoutTheRegion() {
        #expect(LanguageNames.tag(for: "ja-JP") == "ja")
        #expect(LanguageNames.tag(for: "en_GB") == "en")
        #expect(LanguageNames.tag(for: "zh-Hant-TW") == "zh-Hant")
        #expect(LanguageNames.unique(["ja", "en", "ja"]) == ["ja", "en"])
    }

    @Test func federationRestrictionsCanLeaveNoPermittedQuoteAudience() throws {
        var account = author
        account.permittedVisibilities = [.local, .private, .direct]
        let draft = try #require(PostComposer.newQuote(remote, as: account))
        let model = PostComposer(account: account, outbox: RecordingOutbox(), draft: draft) {}
        model.draft.text = "Restricted"
        model.draft.visibility = .public
        #expect(model.visibilities.isEmpty)
        #expect(!model.canSend)
        #expect(!model.canSaveOnServer)
    }

    @Test func remoteQuoteNeedsAnExplicitAudienceAndUsesTheOriginalPost() throws {
        let item = remote
        let draft = try #require(PostComposer.newQuote(item, as: author))
        let outbox = RecordingOutbox()
        let model = PostComposer(account: author, outbox: outbox, draft: draft) {}
        model.prepare(item, as: author)
        #expect(model.source == item)
        #expect(model.draft.needsApproval == true)
        #expect(model.draft.visibility == .private)
        #expect(Set(model.visibilities) == [.public, .unlisted])
        model.draft.text = "My thoughts"
        model.send()
        #expect(outbox.sent.withLock { $0.isEmpty })
        #expect(!model.canSaveOnServer)
        model.draft.visibility = .unlisted
        model.send()
        #expect(outbox.sent.withLock { $0.first?.quoteID } == "original")
        #expect(outbox.sent.withLock { $0.first?.visibility } == .unlisted)
    }

    @Test func legacyQuotePreservesTextAndChecksTheMatchingSourceBeforeSending() {
        var draft = PostDraft()
        draft.quoteID = "original"
        draft.text = "Saved text"
        draft.serverID = "saved"
        draft.visibility = .unlisted
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: draft) {}
        #expect(!model.canSend)
        var other = remote
        other.post.id = "other"
        model.prepare(other, as: author)
        #expect(model.source == nil)
        #expect(!model.canSend)
        model.prepare(remote, as: author)
        #expect(model.canSend)
        #expect(model.draft.text == "Saved text")
        #expect(model.draft.serverID == "saved")
        #expect(model.draft.quoteIsRemote == true)
        model.prepare(nil, as: author)
        #expect(model.source == nil)
    }

    @Test func blockedQuotesDoNotExposeAnOldPreview() throws {
        var item = remote
        let draft = try #require(PostComposer.newQuote(item, as: author))
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: draft) {}
        model.prepare(item, as: author)
        item.post.actions?.allowsQuote = false
        model.prepare(item, as: author)
        #expect(model.targetUnavailable)
        #expect(model.source == nil)
        #expect(PostComposer.newQuote(item, as: author) == nil)
        item.post.actions?.allowsQuote = true
        for visibility in [PostVisibility.direct, .private] {
            var hidden = item
            hidden.post = Post(
                id: "original", accountID: item.author.id, visibility: visibility, createdAt: .now, content: [])
            hidden.post.actions = item.post.actions
            #expect(PostComposer.newQuote(hidden, as: author) == nil)
        }
        item.post.eventID = "event"
        #expect(PostComposer.newQuote(item, as: author) == nil)
    }

    @Test func cameraPhotosUseSeparateTemporaryJPEGs() async throws {
        let bytes = Data([0xff, 0xd8, 0xff, 0xd9])
        let first = try await CameraPhoto.write(bytes)
        defer { try? FileManager.default.removeItem(at: first) }
        let second = try await CameraPhoto.write(bytes)
        defer { try? FileManager.default.removeItem(at: second) }
        #expect(first != second)
        #expect(first.pathExtension == "jpg")
        #expect(try Data(contentsOf: first) == bytes)
        await #expect(throws: CocoaError.self) { try await CameraPhoto.write(Data()) }
    }

    @Test func newDraftUsesServerDefaultsWithoutWideningPrivateReplies() {
        var account = author
        account.postingDefaults = PostingDefaults(
            visibility: .local, language: "ja", requireDescription: true,
            singleUser: true, limit: 8, rules: ["reply": PostRule(automatic: .mentioned, manual: .followers)])
        let draft = PostComposer.newDraft(replyingTo: nil, as: account)
        #expect(draft.language == "ja")
        #expect(draft.visibility == .private)
        #expect(draft.rules["reply"]?.manual == .followers)
        let model = PostComposer(account: account, outbox: RecordingOutbox(), draft: draft) {}
        #expect(!model.visibilities.contains(.local))
        model.draft.text = "123456789"
        #expect(!model.canSend)
        model.draft.text = "123"
        model.draft.media = [DraftMedia(id: "x", name: "Image", mimeType: "image/png")]
        #expect(!model.canSend)
        model.draft.media[0].description = "An image"
        #expect(model.canSend)
        let settings = PostingDefaults(visibility: .public)
        #expect(settings.visibility(for: .public, constrainedBy: .direct) == .direct)
        #expect(settings.visibility(for: .public, constrainedBy: .private) == .private)
        #expect(settings.visibility(for: .local, constrainedBy: .unlisted) == .private)
    }

    @Test func composerToolsRespectRestoredMediaPollAndArticleLimits() {
        var account = author
        account.postingDefaults = PostingDefaults(visibility: .public, limit: 4)
        let model = PostComposer(account: account, outbox: RecordingOutbox(), draft: PostDraft()) {}
        model.draft.text = "🍙🍙🍙"
        model.draft.spoilerText = "CW"
        #expect(model.remaining == -1)
        #expect(!model.canSend)
        model.draft.spoilerText = ""
        #expect(model.remaining == 1)
        #expect(model.canAttach)
        model.draft.poll = DraftPollSettings()
        #expect(!model.canAttach)
        model.draft.poll = nil
        model.draft.savedMedia = [SavedMedia(id: "cover", description: "A photo")]
        model.draft.article = ArticleDraft(title: "Photo")
        #expect(model.remaining == nil)
        #expect(!model.canAttach)
        model.draft.article = nil
        #expect(model.canAttach)
        model.draft.media = (1...3).map { DraftMedia(id: String($0), name: "Image", mimeType: "image/png") }
        #expect(!model.canAttach)
        model.draft.media.removeLast()
        #expect(model.canAttach)
    }

    @Test func aRecipientOnlyEntersTheDirectDraftOnce() {
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: PostComposer.newMessage(as: author))
        {}
        let recipient = Account(id: "bob", displayName: [], handle: "@bob@two.example", avatar: nil)
        model.draft.text = "hello"
        model.addRecipient(recipient)
        model.addRecipient(recipient)
        #expect(model.draft.text == "@bob@two.example hello")
        #expect(model.visibilities == [.direct])
    }

    @Test func articleAutosaveKeepsTheLocalKeyAndConflictCreatesASeparateCopy() async {
        var draft = PostDraft()
        draft.text = "Some text"
        draft.article = ArticleDraft(title: "Article")
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: draft) {}
        await model.autosave(using: ArticleWriter())
        #expect(model.draft.serverID == "saved")
        #expect(model.draft.serverETag == "tag")
        #expect(model.draft.storageTarget == draft.storageTarget)
        model.draft.text = "Local revision"
        await model.autosave(using: ArticleWriter(conflict: true))
        #expect(model.serverConflict)
        #expect(!model.canSend)
        model.saveAsCopy()
        #expect(model.draft.serverID == nil)
        #expect(model.draft.serverETag == nil)
        #expect(model.draft.text == "Local revision")
        #expect(model.canSend)
    }

    @Test func theFocalPointFollowsACoverThatAnAutosaveUploads() async throws {
        var draft = PostDraft()
        draft.article = ArticleDraft(title: "Article")
        draft.media = [DraftMedia(id: "staged", name: "Image", mimeType: "image/png")]
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: draft) {}
        var point = AttachmentFocus()
        point.x = 0.5
        model.setFocus(point, of: "staged")
        await model.autosave(using: ArticleWriter())
        #expect(model.draft.media.isEmpty)
        #expect(model.focus(of: "staged") == point)
        model.setFocus(nil, of: "staged")
        #expect(try #require(model.draft.savedMedia?.first).focus == nil)
        model.draft.savedMedia = nil
        model.setFocus(point, of: "staged")
        #expect(model.focus(of: "staged") == nil)
    }

    @Test func redraftingPreservesPollAndAudienceWithoutStartingAReplyToTheDeletedPost() {
        var post = Post(id: "deleted", accountID: "alice", visibility: .private, createdAt: .now, content: [])
        post.inReplyToID = "parent"
        post.poll = PostPoll(
            id: "poll", options: [.init(title: "Yes", votes: 3), .init(title: "No", votes: 4)],
            multiple: true, voted: true, ownVotes: [0], expired: false,
            expiresAt: post.createdAt.addingTimeInterval(3600), votes: 7)
        let copy = PostComposer.redraft(
            post, source: PostSource(text: "Question", warning: "CW", language: "en"),
            as: author)
        #expect(copy.visibility == .private)
        #expect(copy.replyTo == "parent")
        #expect(copy.poll?.options == ["Yes", "No"])
        #expect(copy.poll?.expiresIn == 3600)
        #expect(copy.poll?.multiple == true)
        #expect(copy.storageTarget != "parent")
    }

    @Test func scheduledPollIsQueuedWithoutChangingTheAutosave() {
        let outbox = RecordingOutbox()
        let model = PostComposer(account: author, outbox: outbox, draft: PostDraft()) {}
        model.draft.text = "When should we meet?"
        model.draft.poll = DraftPollSettings()
        #expect(!model.canSend)
        model.draft.poll?.options = ["Today", "Tomorrow"]
        #expect(model.canSend)
        model.draft.savedMedia = [SavedMedia(id: "existing", description: "Map")]
        #expect(!model.canSend)
        model.draft.savedMedia = nil
        model.schedule(at: .distantPast)
        #expect(!model.isFinished)
        let date = Date.now.addingTimeInterval(3600)
        model.schedule(at: date)
        #expect(model.draft.delivery == nil)
        #expect(outbox.sent.withLock { $0.first?.delivery } == .schedule(date))
    }

    @Test func articlesCannotChangeAudienceOnEditOrUseAReplyOrDirectMessage() {
        var article = PostDraft()
        article.visibility = .private
        article.article = ArticleDraft(title: "Trip")
        article.editingArticleID = "post"
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: article) {}
        model.draft.text = "# Heading"
        #expect(model.visibilities == [.private])
        #expect(model.canSend)
        #expect(!model.canSaveOnServer)
        #expect(!PostDraft(replyTo: "post").canBeArticle)
        #expect(!PostComposer.newMessage(as: author).canBeArticle)
        model.draft.article?.title = ""
        #expect(!model.canSend)
    }

    @Test func mediaAllowsAnEmptyPostButAnArticleNeedsABodyAndAnImageCover() {
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: PostDraft()) {}
        model.draft.media = [DraftMedia(id: "one", name: "scene.mov", mimeType: "video/quicktime")]
        #expect(model.canSend)
        #expect(!model.draft.canBeArticle)
        model.draft.media = [DraftMedia(id: "two", name: "bird.png", mimeType: "image/png")]
        #expect(model.draft.canBeArticle)
        model.draft.article = ArticleDraft(title: "Article")
        #expect(!model.canSend)
        model.draft.text = "First paragraph"
        #expect(model.canSend)
        model.draft.article?.summary = String(repeating: "x", count: 501)
        #expect(!model.canSend)
    }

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

    @Test func aNewMessageIsDirectAndRequiresARecipient() {
        let model = PostComposer(account: author, outbox: RecordingOutbox(), draft: PostComposer.newMessage(as: author))
        {}
        #expect(model.visibilities == [.direct])
        #expect(model.draft.isNewMessage)
        model.draft.text = "Private greeting"
        #expect(!model.canSend)
        model.draft.text = "@bob Hello"
        #expect(model.canSend)
        model.draft.visibility = .public
        #expect(!model.canSend)
    }

    @Test func replyingToMyOwnMessageAddressesTheOtherParticipants() {
        let account = Account(id: author.accountID, displayName: [], handle: "@alice", avatar: nil)
        var post = Post(id: "mine", accountID: author.accountID, visibility: .direct, createdAt: .now, content: [])
        post.actions = PostActions(
            favourited: false, boosted: false, bookmarked: false, allowsBoost: false, allowsReply: true,
            mentions: ["bob": "@bob", "carol": "@carol@two.example", "alice": "@alice"])
        let draft = PostComposer.newDraft(
            replyingTo: TimelineItem(id: post.id, post: post, author: account), as: author)
        #expect(draft.text == "@bob @carol@two.example ")
        #expect(!draft.isNewMessage)
        #expect(draft.visibility == .direct)
        #expect(draft.replyTo == post.id)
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

/// Keeps the draft of each context and the posts that were sent.
final class RecordingOutbox: PostOutbox {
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

    func uploadCover(_ media: DraftMedia, draftID: String, in context: ReaderContext) async throws -> String { "cover" }
    func recover(_ id: String, in context: ReaderContext) throws -> PostDraft { throw CancellationError() }
    func retry(_ id: String, in context: ReaderContext) {}
    func cancel(_ id: String, in context: ReaderContext) {}
    func discard(_ id: String, in context: ReaderContext) {
        saved.withLock { $0[context] = nil }
    }
    func hasWork(in context: ReaderContext) -> Bool { false }

    @concurrent func stage(_ url: URL, mimeType: String, in context: ReaderContext) async throws -> DraftMedia {
        throw CocoaError(.fileReadUnknown)
    }

    @concurrent func copy(of media: DraftMedia) async throws -> URL { throw CocoaError(.fileReadNoSuchFile) }

    func observe(in context: ReaderContext) -> AsyncThrowingStream<[QueuedPost], any Error> {
        AsyncThrowingStream { $0.finish() }
    }
}

private struct ArticleWriter: ArticleSaving {
    var conflict = false
    func saveDraftVersion(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> DraftVersion {
        if conflict { throw TimelineLoadError.problem(title: "Changed", status: 412) }
        return DraftVersion(id: "saved", tag: "tag")
    }
}

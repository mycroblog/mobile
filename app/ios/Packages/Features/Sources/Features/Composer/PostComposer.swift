import Domain
import Foundation
import Observation

/// One editable draft, bound to the account that opened it even when another window switches accounts.
@Observable
final class PostComposer: Identifiable {
    nonisolated let id: String
    private(set) var account: SignedInAccount
    let outbox: any PostOutbox
    private let finish: () -> Void

    var draft: PostDraft {
        didSet { save() }
    }
    private(set) var isAutosaving = false
    private(set) var serverConflict = false
    private(set) var lastSaved: PostDraft?
    private(set) var autosaveFailed = false
    @ObservationIgnored private var attempt: (draft: PostDraft, key: String)?
    private(set) var hasUnsavedChanges = false
    /// The files being added: how many are done, of how many.
    private(set) var importing: (done: Int, total: Int)?
    @ObservationIgnored private var importTask: Task<Void, Never>?
    var isAddingMedia: Bool { importing != nil }
    private(set) var isFinished = false
    var errorMessage: String?

    init(account: SignedInAccount, outbox: any PostOutbox, draft: PostDraft, finish: @escaping () -> Void) {
        id = draft.id
        self.account = account
        self.outbox = outbox
        var restored = draft
        if restored.editingArticleID == nil, restored.eventID == nil, restored.quoteID == nil,
            let allowed = account.permittedVisibilities,
            !allowed.contains(restored.visibility)
        {
            restored.visibility =
                allowed.first {
                    PostingDefaults(visibility: restored.visibility).visibility(
                        for: $0, constrainedBy: restored.visibility) == $0
                        && restored.allowedVisibilities(singleUser: account.postingDefaults?.singleUser == true)
                            .contains($0)
                } ?? restored.visibility
        }
        self.draft = restored
        if draft.serverID != nil { lastSaved = draft }
        self.finish = finish
    }

    /// Only the source ID and audience are persisted. The preview belongs to this presentation.
    private(set) var source: TimelineItem?
    private(set) var targetUnavailable = false
    private(set) var previewFailed = false
    var targetID: String? { draft.quoteID ?? draft.replyTo }

    private var validTarget: Bool {
        !targetUnavailable && draft.hasValidQuoteVisibility
            && (draft.quoteID == nil || (draft.quoteIsRemote != nil && draft.quoteVisibility != nil))
    }

    func updateAccount(_ current: SignedInAccount) {
        guard account.id == current.id else { return }
        account = current
    }

    func prepare(_ item: TimelineItem?, as current: SignedInAccount) {
        guard current.id == account.id else { return }
        updateAccount(current)
        source = nil
        previewFailed = false
        targetUnavailable = false
        guard let item else { return }
        guard item.post.id == targetID, item.author.id == item.post.accountID, item.post.eventID == draft.eventID,
            draft.quoteID != nil ? item.post.canQuote(by: account.accountID) : item.post.actions?.allowsReply != false
        else {
            targetUnavailable = true
            return
        }
        source = item
        var updated = draft
        if draft.quoteID != nil {
            updated.quoteVisibility = item.post.visibility
            updated.quoteIsRemote = item.author.isRemote
            updated.needsApproval = item.post.actions?.requiresQuoteApproval
        } else {
            updated.replyVisibility = item.post.visibility
            updated.needsApproval = item.post.actions?.requiresReplyApproval
        }
        if updated != draft { draft = updated }
    }

    func restoreSource(using client: any SocialService) async {
        guard let id = targetID, source == nil else { return }
        previewFailed = false
        do {
            let item = try await client.preview(id)
            guard !Task.isCancelled, !isFinished, targetID == id, source == nil else { return }
            prepare(item, as: account)
        } catch {
            guard !Task.isCancelled, !isFinished, targetID == id, source == nil else { return }
            if error as? TimelineLoadError == .notFound { targetUnavailable = true }
            previewFailed = true
        }
    }

    static func newQuote(_ item: TimelineItem, as account: SignedInAccount) -> PostDraft? {
        guard item.post.accountID == item.author.id, item.post.canQuote(by: account.accountID) else { return nil }
        var draft = PostDraft()
        draft.quoteID = item.post.id
        draft.quoteVisibility = item.post.visibility
        draft.quoteIsRemote = item.author.isRemote
        draft.needsApproval = item.post.actions?.requiresQuoteApproval
        draft.apply(account.postingDefaults ?? PostingDefaults(visibility: .private))
        return draft
    }

    static func redraft(_ post: Post, source: PostSource, as account: SignedInAccount) -> PostDraft {
        var copy = PostDraft(replyTo: post.inReplyToID)
        copy.separateDraft = true
        copy.text = source.text
        copy.spoilerText = source.warning
        copy.language = LanguageNames.forNewPosts(source.language, account.postingDefaults?.language)
        copy.sensitive = post.isSensitive
        copy.visibility = post.visibility
        if post.inReplyToID != nil || post.visibility == .direct { copy.replyVisibility = post.visibility }
        copy.quoteID = post.actions?.quotedPostID
        copy.rules = post.actions?.rules ?? [:]
        copy.eventID = post.eventID
        copy.savedMedia = post.media.map {
            var attachment = SavedMedia(id: $0.id, description: $0.description ?? "")
            attachment.fromPost = true
            attachment.preview = $0.preview
            return attachment
        }
        if let poll = post.poll {
            var settings = DraftPollSettings()
            settings.options = poll.options.map(\.title)
            settings.multiple = poll.multiple
            settings.hideTotals = poll.options.allSatisfy { $0.votes == nil }
            if let end = poll.expiresAt {
                settings.expiresIn = min(2_592_000, max(300, Int(end.timeIntervalSince(post.createdAt))))
            }
            copy.poll = settings
        }
        return copy
    }

    static func newMessage(as account: SignedInAccount) -> PostDraft {
        var draft = PostDraft()
        draft.language = LanguageNames.forNewPosts(account.postingDefaults?.language)
        draft.replyVisibility = .direct
        draft.visibility = .direct
        return draft
    }

    static func newDraft(replyingTo item: TimelineItem?, as account: SignedInAccount) -> PostDraft {
        var draft = PostDraft(replyTo: item?.post.id)
        draft.language = LanguageNames.forNewPosts(account.postingDefaults?.language)
        if let event = item?.post.eventID {
            draft.eventID = event
            return draft
        }
        if let item {
            draft.needsApproval = item.post.actions?.requiresReplyApproval
            draft.replyVisibility = item.post.visibility
            draft.visibility = item.post.visibility
            if draft.visibility == .direct {
                var recipients = item.post.actions?.mentions ?? [:]
                if let handle = item.author.handle { recipients[item.author.id] = handle }
                recipients.removeValue(forKey: account.accountID)
                draft.text = Set(recipients.values).sorted().map { $0 + " " }.joined()
            }
        }
        if let defaults = account.postingDefaults {
            draft.apply(defaults)
        } else if item == nil {
            draft.visibility = .private
        }
        return draft
    }

    /// The tag of the language that the post is sent with, or empty for an edited article that has none.
    var language: String {
        get { draft.shownLanguage(account.postingDefaults) ?? "" }
        set { draft.language = newValue }
    }

    /// A reply cannot make the conversation more public.
    var visibilities: [PostVisibility] {
        if draft.editingArticleID != nil { return [draft.visibility] }
        if draft.eventID != nil { return [draft.visibility] }
        return draft.allowedVisibilities(singleUser: account.postingDefaults?.singleUser == true)
            .filter { account.permittedVisibilities?.contains($0) != false }
    }

    var needsDescriptions: Bool { account.postingDefaults?.requireDescription == true && draft.needsDescriptions }
    var remaining: Int? {
        guard draft.article == nil, let limit = account.postingDefaults?.limit else { return nil }
        // The server counts code points: a family emoji is several of them.
        return limit - draft.text.unicodeScalars.count - draft.spoilerText.unicodeScalars.count
    }

    func addRecipient(_ recipient: Account) {
        guard draft.visibility == .direct, let handle = recipient.handle, recipient.id != account.accountID,
            !draft.text.split(whereSeparator: \.isWhitespace).contains(where: { $0.lowercased() == handle.lowercased() }
            )
        else { return }
        draft.text = handle + " " + draft.text
    }

    var canSaveOnServer: Bool {
        validTarget && !isFinished && !isAddingMedia && !isAutosaving && !serverConflict && !hasUnsavedChanges
            && draft.eventID == nil
            && draft.editingArticleID == nil
            && (draft.article == nil || draft.canBeArticle) && visibilities.contains(draft.visibility)
    }

    var canSend: Bool {
        validTarget && !isFinished && !isAddingMedia && !isAutosaving && !serverConflict && !hasUnsavedChanges
            && visibilities.contains(draft.visibility)
            && !needsDescriptions && (remaining ?? 0) >= 0
            && (!draft.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                || (draft.article == nil && draft.attachmentCount > 0))
            && (draft.visibility != .direct
                || draft.text.split(whereSeparator: { $0.isWhitespace }).contains {
                    $0.hasPrefix("@") && $0.count > 1
                })
            && (draft.poll == nil || (draft.attachmentCount == 0 && draft.poll?.isValid == true))
            && (draft.article == nil || (draft.canBeArticle && draft.article?.isValid == true))
            && draft.language.count <= 35
    }

    var mayWriteArticle: Bool {
        account.postingDefaults?.restrictedArticles != true || account.articlePermission == true
    }

    /// The cover that an autosave uploaded last, and the ID that it has on the server.
    @ObservationIgnored private var savedCover: (staged: String, saved: String)?

    /// The focal point of the attachment that was added as `id`.
    func focus(of id: String) -> AttachmentFocus? {
        if let staged = draft.media.first(where: { $0.id == id }) { return staged.focus }
        let id = savedCover?.staged == id ? savedCover?.saved : id
        return draft.savedMedia?.first { $0.id == id }?.focus
    }

    func setFocus(_ focus: AttachmentFocus?, of id: String) {
        if let index = draft.media.firstIndex(where: { $0.id == id }) {
            draft.media[index].focus = focus
            return
        }
        let id = savedCover?.staged == id ? savedCover?.saved : id
        guard let index = draft.savedMedia?.firstIndex(where: { $0.id == id }) else { return }
        draft.savedMedia?[index].focus = focus
    }

    func autosave(using client: any ArticleSaving) async {
        guard draft.article != nil, draft.scheduledAt == nil, canSaveOnServer, draft != lastSaved,
            !draft.text.isEmpty || draft.article?.title.isEmpty == false
        else { return }
        isAutosaving = true
        autosaveFailed = false
        defer { isAutosaving = false }
        do {
            if let cover = draft.media.first {
                let uploaded = try await outbox.uploadCover(cover, draftID: id, in: account.context)
                guard let current = draft.media.first, cover.id == current.id, draft.article != nil else { return }
                var updated = draft
                updated.media.removeAll()
                var saved = SavedMedia(id: uploaded, description: current.description)
                saved.focus = current.focus
                updated.savedMedia = [saved]
                savedCover = (cover.id, uploaded)
                draft = updated
                guard !hasUnsavedChanges else { return }
            }
            let snapshot = draft
            let key = attempt?.draft == snapshot ? attempt?.key ?? UUID().uuidString : UUID().uuidString
            attempt = (snapshot, key)
            let version = try await client.saveDraftVersion(snapshot, mediaIDs: [], key: key)
            guard let tag = version.tag, !tag.isEmpty else { throw TimelineLoadError.invalidAnswer }
            var saved = snapshot
            saved.originalTarget = snapshot.storageTarget
            saved.serverID = version.id
            saved.serverETag = tag
            var edited = draft
            edited.originalTarget = snapshot.storageTarget
            edited.serverID = version.id
            edited.serverETag = tag
            lastSaved = saved
            attempt = nil
            draft = edited
        } catch TimelineLoadError.problem(_, 412) {
            serverConflict = true
        } catch {
            autosaveFailed = true
        }
    }

    func saveAsCopy() {
        guard serverConflict else { return }
        var copy = draft
        copy.originalTarget = draft.storageTarget
        copy.serverID = nil
        copy.serverETag = nil
        copy.scheduledAt = nil
        attempt = nil
        lastSaved = nil
        serverConflict = false
        draft = copy
    }

    func save() {
        guard !isFinished else { return }
        do {
            try outbox.save(draft, in: account.context)
            hasUnsavedChanges = false
        } catch {
            hasUnsavedChanges = true
        }
    }

    func send() {
        guard canSend else { return }
        enqueue(draft.serverID == nil ? nil : .publish)
    }

    func saveOnServer() {
        guard canSaveOnServer else { return }
        enqueue(.save)
    }

    func schedule(at date: Date) {
        guard canSaveOnServer, canSend, date > .now else { return }
        enqueue(.schedule(date))
    }

    private func enqueue(_ delivery: DraftDelivery?) {
        do {
            var queued = draft
            queued.delivery = delivery
            if delivery != .save { queued.settleLanguage(account.postingDefaults) }
            try outbox.send(queued, in: account.context)
            isFinished = true
            finish()
        } catch {
            errorMessage = String(localized: "Could not queue this post. Your draft is still here.")
        }
    }

    /// How many more attachments the post takes.
    var attachmentRoom: Int {
        guard !isAddingMedia, !isFinished, draft.poll == nil else { return 0 }
        return max(0, (draft.article == nil ? 4 : 1) - draft.attachmentCount)
    }
    var canAttach: Bool { attachmentRoom > 0 }

    /// Adds the files that `loads` give, one after the other, until ``cancelImport()``.
    func importMedia(_ loads: [@MainActor () async throws -> ImportedMedia]) {
        guard importTask == nil else { return }
        importTask = Task {
            await addMedia(loads)
            if !Task.isCancelled { importTask = nil }
        }
    }

    /// Stops adding files at once, even where the system goes on with its own download. The ones already added stay.
    func cancelImport() {
        importTask?.cancel()
        importTask = nil
        importing = nil
    }

    func addMedia(_ loads: [@MainActor () async throws -> ImportedMedia]) async {
        let accepted = loads.prefix(attachmentRoom)
        guard !accepted.isEmpty else { return }
        importing = (0, accepted.count)
        for (index, load) in accepted.enumerated() {
            do {
                try await add(load)
            } catch {
                // Letting go of a file the person stopped waiting for is not a failure.
                if Task.isCancelled || isFinished { return }
                errorMessage = String(
                    localized: "Could not add this media. Check the file format and available storage.")
            }
            guard !Task.isCancelled else { return }
            importing = (index + 1, accepted.count)
        }
        importing = nil
    }

    private func add(_ load: @MainActor () async throws -> ImportedMedia) async throws {
        let file = try await load()
        defer { file.release() }
        try Task.checkCancellation()
        guard draft.article == nil || file.mimeType.hasPrefix("image/") else { throw CocoaError(.fileReadUnknown) }
        let picture = await DraftThumbnails.make(file.url, mimeType: file.mimeType)
        let attachment = try await outbox.stage(file.url, mimeType: file.mimeType, in: account.context)
        guard !isFinished, !Task.isCancelled else { return }
        if let picture { DraftThumbnails.shared.store(picture, for: attachment.id) }
        draft.media.append(attachment)
    }

    /// Whether closing the composer would leave something the person wrote or added. The names a reply starts with do
    /// not count.
    var hasContent: Bool {
        draft.text.split(whereSeparator: \.isWhitespace).contains { !$0.hasPrefix("@") }
            || !draft.spoilerText.isEmpty || draft.attachmentCount > 0 || draft.poll != nil || draft.article != nil
    }

    /// Deletes the draft from this device.
    func deleteDraft() {
        cancelImport()
        do {
            try outbox.discard(draft.id, in: account.context)
            isFinished = true
            finish()
        } catch {
            errorMessage = String(localized: "Could not delete the draft. Try again.")
        }
    }
}

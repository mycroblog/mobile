import Domain
import Foundation
import Observation

/// One editable draft, bound to the account that opened it even when another window switches accounts.
@Observable
final class PostComposer: Identifiable {
    nonisolated let id: String
    let account: SignedInAccount
    private let outbox: any PostOutbox
    private let finish: () -> Void

    var draft: PostDraft {
        didSet { save() }
    }
    private(set) var hasUnsavedChanges = false
    private(set) var isAddingMedia = false
    private(set) var isFinished = false
    var errorMessage: String?

    init(account: SignedInAccount, outbox: any PostOutbox, draft: PostDraft, finish: @escaping () -> Void) {
        id = draft.id
        self.account = account
        self.outbox = outbox
        self.draft = draft
        self.finish = finish
    }

    static func newMessage() -> PostDraft {
        var draft = PostDraft()
        draft.replyVisibility = .direct
        draft.visibility = .direct
        return draft
    }

    static func newDraft(replyingTo item: TimelineItem?, as account: SignedInAccount) -> PostDraft {
        var draft = PostDraft(replyTo: item?.post.id)
        if let item {
            draft.replyVisibility = item.post.visibility
            draft.visibility = item.post.visibility
            if draft.visibility == .direct {
                var recipients = item.post.actions?.mentions ?? [:]
                if let handle = item.author.handle { recipients[item.author.id] = handle }
                recipients.removeValue(forKey: account.accountID)
                draft.text = Set(recipients.values).sorted().map { $0 + " " }.joined()
            }
        }
        return draft
    }

    /// A reply cannot make the conversation more public.
    var visibilities: [PostVisibility] {
        switch draft.replyVisibility {
        case .direct: [.direct]
        case .private: [.private, .direct]
        case .local: [.local, .private, .direct]
        case .unlisted: [.unlisted, .private, .direct]
        case .public, nil: PostVisibility.allCases
        }
    }

    var canSend: Bool {
        !isFinished && !isAddingMedia && !hasUnsavedChanges && visibilities.contains(draft.visibility)
            && !draft.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && (draft.visibility != .direct
                || draft.text.split(whereSeparator: { $0.isWhitespace }).contains {
                    $0.hasPrefix("@") && $0.count > 1
                })
            && draft.language.count <= 35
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
        do {
            try outbox.send(draft, in: account.context)
            isFinished = true
            finish()
        } catch {
            errorMessage = String(localized: "Could not queue this post. Your draft is still here.")
        }
    }

    func addMedia(_ load: () async throws -> ImportedMedia) async {
        guard !isAddingMedia, !isFinished, draft.media.count < 4 else { return }
        isAddingMedia = true
        defer { isAddingMedia = false }
        do {
            let file = try await load()
            defer { file.release() }
            let attachment = try await outbox.stage(file.url, mimeType: file.mimeType, in: account.context)
            draft.media.append(attachment)
        } catch {
            errorMessage = String(localized: "Could not add this media. Check the file format and available storage.")
        }
    }
}

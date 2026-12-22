import API
import Domain
import Foundation
import GRDB

extension PostingStore {
    /// The containing app owns these files after import. Copy before committing, then unlink the shared copies.
    /// A crash anywhere in the handoff leaves either a complete manifest or a complete outbox row (or both).
    func importShare(_ share: SharedPost, from inbox: ShareInbox, uploaded: [String]) throws -> StoredPost {
        var post = StoredPost(context: share.context, draft: share.draft)
        post.fromShare = true
        post.key = share.key
        post.deadline = share.deadline
        post.uploaded = uploaded
        post.isUnsent = inbox.failed(share) || post.expired(at: .now) || account(share.context)?.needsSignIn == true
        if account(share.context)?.needsSignIn == true { post.failure = .signIn }
        let manager = FileManager.default
        var copied: [URL] = []
        defer {
            for url in copied { try? manager.removeItem(at: url) }
        }
        for (index, media) in share.draft.media.enumerated() {
            let destination = file(media.id)
            if !manager.fileExists(atPath: destination.path(percentEncoded: false)) {
                // Without its upload the post is kept as unsent, so that its author can add the file again.
                guard manager.fileExists(atPath: inbox.file(media).path(percentEncoded: false)) else {
                    if index >= uploaded.count {
                        post.isUnsent = true
                        post.failure = .missingFile
                    }
                    continue
                }
                let partial = destination.appendingPathExtension("partial")
                try? manager.removeItem(at: partial)
                defer { try? manager.removeItem(at: partial) }
                try manager.copyItem(at: inbox.file(media), to: partial)
                try manager.moveItem(at: partial, to: destination)
                copied.append(destination)
            }
        }
        let result = try writer.write { db in
            guard self.account(share.context) != nil else { throw AuthenticationError.signedOut }
            if let existing = try StoredPost.read(db, where: "id = ?", [share.draft.id]).first {
                guard existing.key == share.key, existing.context == share.context else { throw CancellationError() }
                return existing
            }
            for media in share.draft.media {
                try db.execute(
                    sql: "INSERT INTO attachment (id, context, owner) VALUES (?, ?, ?)",
                    arguments: [media.id, share.context.key, share.draft.id])
            }
            try post.write(db)
            return post
        }
        copied.removeAll()
        inbox.remove(share)
        return result
    }
}

/// Only the containing app drains the handoff. Its foreground and background entry points can run concurrently.
actor ShareReceiver {
    private let inbox: ShareInbox
    private let store: PostingStore
    /// The shares that could not be taken over since the last call of ``takeFailures()``.
    private var failures: [String] = []

    init(inbox: ShareInbox, store: PostingStore) {
        self.inbox = inbox
        self.store = store
    }

    func receive(finished: String?) -> [StoredPost] {
        var imported = [StoredPost]()
        for share in inbox.pending() {
            guard store.account(share.context) != nil else { continue }
            let uploaded = inbox.uploaded(share)
            // While an extension owns a transfer, let the OS deliver its events. An interrupted submission
            // with no callback can be replayed by the app under the original idempotency keys.
            let ready = !share.draft.media.isEmpty && uploaded.count == share.draft.media.count
            guard ready || inbox.failed(share) || share.key == finished || share.createdAt.timeIntervalSinceNow < -120
            else { continue }
            do {
                imported.append(try store.importShare(share, from: inbox, uploaded: uploaded))
            } catch {
                // Such as a full device. It stays in the inbox for the next attempt, and its author hears of it once.
                guard !inbox.failed(share), store.account(share.context) != nil else { continue }
                inbox.fail(share)
                failures.append(share.draft.id)
            }
        }
        return imported
    }

    func takeFailures() -> [String] {
        defer { failures = [] }
        return failures
    }

    func forget(_ context: ReaderContext) {
        for share in inbox.pending() where share.context == context {
            if !share.draft.media.isEmpty {
                inbox.session(identifier: share.sessionIdentifier).invalidateAndCancel()
            }
            inbox.remove(share)
            ShareNotice.clear([share.draft.id])
        }
    }
}

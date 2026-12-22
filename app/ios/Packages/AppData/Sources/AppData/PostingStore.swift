import API
import Domain
import Foundation
import GRDB
import Synchronization

/// One immutable payload per send. A draft has no key. Only an explicit retry after failure changes the key.
struct StoredPost: Sendable, Codable, Equatable {
    let context: ReaderContext
    fileprivate(set) var draft: PostDraft
    var key: String?
    var fromShare: Bool?
    /// A save and scheduling or publishing it are separate server operations.
    var savedServerID: String?
    var deadline: Date?
    var nextAttempt: Date?
    var failures = 0
    var refreshToken = false
    var uploaded: [String] = []
    var isUnsent = false
    /// What the server said.
    var reason: String?
    var failure: PostFailure?
    var decisionID: String?

    mutating func enqueue(now: Date) {
        key = UUID().uuidString
        deadline = now.addingTimeInterval(24 * 3600)
        failures = 0
        refreshToken = false
        if savedServerID == nil { uploaded = [] }
        resume()
    }

    /// Goes on with the same key: what the server already took is not posted twice.
    mutating func resume() {
        isUnsent = false
        reason = nil
        failure = nil
        decisionID = nil
        nextAttempt = nil
    }

    mutating func stop(_ why: PostFailure) {
        isUnsent = true
        failure = why
    }

    mutating func failed(_ error: any Error, now: Date) {
        var delay: Int?
        switch error {
        case TimelineLoadError.rateLimited(let retry), OAuthError.rateLimited(let retry):
            delay = retry
        case TimelineLoadError.problem(let title, let status):
            reason = title
            if status < 500 && status != 408 { stop(.refused) }
        case let rejection as PostRejection:
            reason = rejection.text
            decisionID = rejection.decisionID
            stop(.refused)
        case TimelineLoadError.notFound:
            let belongs = draft.replyTo ?? draft.quoteID ?? draft.eventID ?? draft.editingArticleID
            stop(belongs == nil ? .unconfirmed : .targetGone)
        case let problem as AttachmentProblem:
            stop(problem == .missing ? .missingFile : .media)
        case TimelineLoadError.invalidAnswer, is DecodingError:
            stop(.unconfirmed)
        default: break
        }
        failures += 1
        let seconds = max(1, delay ?? min(300, 1 << min(failures, 9)))
        nextAttempt = now.addingTimeInterval(TimeInterval(seconds))
    }

    func expired(at now: Date) -> Bool { deadline.map { now >= $0 } ?? false }

    /// What the screens show of it, while `transfer` of the attachment being uploaded has left the device.
    func presentation(transfer: Double) -> QueuedPost {
        var result = QueuedPost(draft: draft, isUnsent: isUnsent, reason: reason)
        result.editable = key == nil
        result.failure = failure
        result.decisionID = decisionID
        if !isUnsent, uploadKey != nil {
            result.progress = min(1, (Double(uploaded.count) + transfer) / Double(draft.media.count))
        }
        return result
    }

    func write(_ db: Database) throws {
        try db.execute(
            sql: """
                INSERT INTO outbox (id, context, target, sendKey, record) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET record = excluded.record, sendKey = excluded.sendKey, target = excluded.target
                """, arguments: [draft.id, context.key, draft.storageTarget, key, try JSONEncoder().encode(self)])
    }

    static func read(_ db: Database, where condition: String = "1", _ arguments: StatementArguments = []) throws
        -> [Self]
    {
        try Data.fetchAll(
            db, sql: "SELECT record FROM outbox WHERE \(condition) ORDER BY rowid DESC", arguments: arguments
        )
        .map { try JSONDecoder().decode(Self.self, from: $0) }
    }
}

/// What is wrong with an attachment of a post that is being sent.
enum AttachmentProblem: Error { case missing, failed }

/// How much of each upload has left the device, by the key of the upload. It is worth nothing after a relaunch.
final class UploadProgress: Sendable {
    private struct State {
        var fractions = [String: Double]()
        var observers = [UUID: AsyncStream<Void>.Continuation]()
    }

    private let state = Mutex(State())

    func fraction(of key: String?) -> Double {
        state.withLock { state in key.flatMap { state.fractions[$0] } ?? 0 }
    }

    /// Records a step of at least one percent, or the start over of an upload.
    func report(_ fraction: Double, of key: String) {
        state.withLock { state in
            let known = state.fractions[key] ?? 0
            guard fraction < known || fraction >= known + 0.01 else { return }
            state.fractions[key] = fraction
            for observer in state.observers.values { observer.yield() }
        }
    }

    func forget(_ key: String) { state.withLock { _ = $0.fractions.removeValue(forKey: key) } }

    func changes() -> AsyncStream<Void> {
        let (stream, continuation) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
        let id = UUID()
        state.withLock { $0.observers[id] = continuation }
        continuation.onTermination = { [weak self] _ in
            self?.state.withLock { _ = $0.observers.removeValue(forKey: id) }
        }
        return stream
    }
}

/// Separate from the purgeable timeline cache. Never hold a transaction across a transfer.
final class PostingStore: Sendable {
    let directory: URL
    let writer: DatabaseQueue
    let account: @Sendable (ReaderContext) -> SignedInAccount?
    let progress = UploadProgress()

    init(directory: URL, account: @escaping @Sendable (ReaderContext) -> SignedInAccount?) throws {
        self.directory = directory
        self.account = account
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        writer = try DatabaseQueue(path: directory.appending(path: "posts.sqlite").path(percentEncoded: false))
        try writer.write { db in
            try db.execute(
                sql: """
                    CREATE TABLE IF NOT EXISTS outbox (
                        id TEXT PRIMARY KEY, context TEXT NOT NULL, target TEXT NOT NULL,
                        sendKey TEXT UNIQUE, record BLOB NOT NULL);
                    CREATE UNIQUE INDEX IF NOT EXISTS draft ON outbox(context, target) WHERE sendKey IS NULL;
                    CREATE TABLE IF NOT EXISTS attachment (
                        id TEXT PRIMARY KEY, context TEXT NOT NULL, owner TEXT);
                    """)
        }
    }

    func file(_ id: String) -> URL { directory.appending(component: id) }

    func save(_ draft: PostDraft, in context: ReaderContext, sending: Bool) throws -> String? {
        guard !sending || draft.hasValidQuoteVisibility else { throw TimelineLoadError.invalidAnswer }
        let (key, removed) = try writer.write { db in
            guard let account = self.account(context), !account.needsSignIn else { throw AuthenticationError.signedOut }
            let old = try StoredPost.read(db, where: "id = ?", [draft.id]).first
            if let old {
                guard old.context == context, old.key == nil, old.draft.storageTarget == draft.storageTarget else {
                    throw CancellationError()
                }
            }
            for media in draft.media {
                try db.execute(
                    sql: """
                        UPDATE attachment SET owner = ? WHERE id = ? AND context = ? AND (owner IS NULL OR owner = ?)
                        """, arguments: [draft.id, media.id, context.key, draft.id])
                guard db.changesCount == 1 else { throw CocoaError(.fileNoSuchFile) }
            }
            let removed = (old?.draft.media ?? []).filter { item in !draft.media.contains { $0.id == item.id } }
            for media in removed {
                try db.execute(sql: "DELETE FROM attachment WHERE id = ?", arguments: [media.id])
            }
            var post = StoredPost(context: context, draft: draft)
            if sending { post.enqueue(now: .now) }
            try post.write(db)
            return (post.key, removed)
        }
        for item in removed { try? FileManager.default.removeItem(at: file(item.id)) }
        return key
    }

    /// Move a failed, immutable send back to an independent editable document in one transaction.
    /// The existing media remain attached to its ID. Never overwrite a newer draft at the old target.
    func recover(_ id: String, in context: ReaderContext) throws -> PostDraft {
        try writer.write { db in
            guard let account = self.account(context), !account.needsSignIn,
                let post = try StoredPost.read(db, where: "context = ? AND id = ?", [context.key, id]).first,
                post.isUnsent, post.key != nil
            else { throw CancellationError() }
            var draft = post.draft
            draft.delivery = nil
            draft.originalTarget = nil
            draft.separateDraft = true
            draft.serverID = nil
            draft.serverETag = nil
            draft.scheduledAt = nil
            try StoredPost(context: context, draft: draft).write(db)
            return draft
        }
    }

    func retry(_ id: String, in context: ReaderContext) throws -> String? {
        try writer.write { db in
            guard let account = self.account(context), !account.needsSignIn,
                var post = try StoredPost.read(db, where: "context = ? AND id = ?", [context.key, id]).first,
                post.isUnsent
            else { throw CancellationError() }
            if post.failure == .canceled, !post.expired(at: .now) {
                post.resume()
            } else {
                if post.draft.delivery != .save { post.draft.settleLanguage(account.postingDefaults) }
                post.enqueue(now: .now)
            }
            try post.write(db)
            return post.key
        }
    }

    /// Stops a post that is being sent. It stays, with the key that says to the server which post it is.
    func cancel(_ id: String, in context: ReaderContext) throws -> String? {
        try writer.write { db in
            guard var post = try StoredPost.read(db, where: "context = ? AND id = ?", [context.key, id]).first,
                let key = post.key, !post.isUnsent
            else { return nil }
            post.stop(.canceled)
            try post.write(db)
            return key
        }
    }

    func remove(in context: ReaderContext, id: String? = nil, matching key: String? = nil) throws -> [String] {
        let (keys, files, notices) = try writer.write { db -> ([String], [String], [String]) in
            let records = try StoredPost.read(db, where: "context = ?", [context.key])
                .filter { (id == nil || $0.draft.id == id) && (key == nil || $0.key == key) }
            var files = [String]()
            for post in records {
                try db.execute(sql: "DELETE FROM outbox WHERE id = ?", arguments: [post.draft.id])
                try db.execute(sql: "DELETE FROM attachment WHERE owner = ?", arguments: [post.draft.id])
                files += post.draft.media.map(\.id)
            }
            if id == nil {
                files += try String.fetchAll(
                    db, sql: "SELECT id FROM attachment WHERE context = ?", arguments: [context.key])
                try db.execute(sql: "DELETE FROM attachment WHERE context = ?", arguments: [context.key])
            }
            return (records.compactMap(\.key), files, records.filter { $0.fromShare == true }.map { $0.draft.id })
        }
        ShareNotice.clear(notices)
        for id in files { try? FileManager.default.removeItem(at: file(id)) }
        return keys
    }

    func update(_ key: String, _ change: (inout StoredPost) -> Void) throws {
        try writer.write { db in
            guard var post = try StoredPost.read(db, where: "sendKey = ?", [key]).first, !post.isUnsent else { return }
            change(&post)
            try post.write(db)
        }
    }

    func register(_ media: DraftMedia, in context: ReaderContext) throws {
        try writer.write { db in
            guard let account = self.account(context), !account.needsSignIn else { throw AuthenticationError.signedOut }
            try db.execute(
                sql: "INSERT INTO attachment (id, context) VALUES (?, ?)", arguments: [media.id, context.key])
        }
    }

    /// The delegate's write wakes the sender. Reconcile with the OS periodically in case an event was lost.
    func waitForUpload(_ post: StoredPost, until deadline: Date) async throws {
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask {
                let observation = ValueObservation.tracking { db in
                    try StoredPost.read(db, where: "id = ?", [post.draft.id]).first
                }
                for try await current in observation.values(in: self.writer) {
                    if current != post { return }
                }
            }
            group.addTask {
                try await Task.sleep(for: .seconds(max(0, min(120, deadline.timeIntervalSinceNow))))
            }
            defer { group.cancelAll() }
            try await group.next()
        }
    }

    func observe(in context: ReaderContext) -> AsyncThrowingStream<[QueuedPost], any Error> {
        AsyncThrowingStream { continuation in
            let latest = PostingFeed(progress: progress, continuation: continuation)
            let task = Task {
                do {
                    try await withThrowingTaskGroup(of: Void.self) { group in
                        group.addTask {
                            let observation = ValueObservation.tracking { db in
                                try StoredPost.read(
                                    db, where: "context = ? AND (sendKey IS NOT NULL OR target LIKE 'separate:%')",
                                    [context.key])
                            }.removeDuplicates()
                            for try await posts in observation.values(in: self.writer) { latest.show(posts) }
                        }
                        group.addTask {
                            for await _ in self.progress.changes() { latest.show(nil) }
                        }
                        defer { group.cancelAll() }
                        try await group.next()
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

/// Joins the rows of the store with the transfers, and passes on what looks different.
private final class PostingFeed: Sendable {
    private struct State {
        var posts: [StoredPost]?
        var shown: [QueuedPost]?
    }

    private let state = Mutex(State())
    private let progress: UploadProgress
    private let continuation: AsyncThrowingStream<[QueuedPost], any Error>.Continuation

    init(progress: UploadProgress, continuation: AsyncThrowingStream<[QueuedPost], any Error>.Continuation) {
        self.progress = progress
        self.continuation = continuation
    }

    /// Shows `posts`, or the known ones with the newest progress.
    func show(_ posts: [StoredPost]?) {
        state.withLock { state in
            if let posts { state.posts = posts }
            guard let known = state.posts else { return }
            let shown = known.map { $0.presentation(transfer: progress.fraction(of: $0.uploadKey)) }
            guard shown != state.shown else { return }
            state.shown = shown
            continuation.yield(shown)
        }
    }
}

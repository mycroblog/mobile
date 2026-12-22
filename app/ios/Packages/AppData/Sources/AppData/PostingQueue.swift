import API
import Domain
import Foundation
import GRDB
import Synchronization

/// The app owns one outbox. Jobs belong to accounts rather than windows and outlive account switches.
public final class PostingQueue: PostOutbox {
    private let accounts: AccountManager
    private let store: PostingStore
    private let uploads: URLSession
    private let delegate: UploadDelegate
    private let shareInbox: ShareInbox?
    private let receiver: ShareReceiver?
    @MainActor private var shareCompletions = [String: () -> Void]()
    @MainActor private var shareSessions = [String: URLSession]()
    private struct Worker {
        let id: UUID
        let task: Task<Void, Never>
    }

    private let workers = Mutex([String: Worker]())

    public static func app(accounts: AccountManager) throws -> PostingQueue {
        try PostingQueue(
            directory: URL.applicationSupportDirectory.appending(path: "Outbox"),
            accounts: accounts, shareInbox: ShareInbox())
    }

    public init(
        directory: URL, accounts: AccountManager, sessionIdentifier: String = "dev.mycroblog.app.posting",
        shareInbox: ShareInbox? = nil
    ) throws {
        self.accounts = accounts
        store = try PostingStore(directory: directory) { context in
            accounts.accounts().first { $0.context == context }
        }
        self.shareInbox = shareInbox
        receiver = shareInbox.map { [store] in ShareReceiver(inbox: $0, store: store) }
        delegate = UploadDelegate(store: store)
        let configuration = URLSessionConfiguration.background(withIdentifier: sessionIdentifier)
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForResource = 24 * 3600
        uploads = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        accounts.attach(self)
    }

    /// Reconcile system transfers and local posts both on a normal launch and on a background wake.
    public func start() {
        if let shareInbox {
            Task {
                shareInbox.removeAbandoned()
                await receiveShares()
            }
        }
        guard let records = try? store.writer.read({ try StoredPost.read($0, where: "sendKey IS NOT NULL") })
        else { return }
        for post in records where !post.isUnsent {
            if let key = post.key { run(key) }
        }
    }

    /// If the extension was interrupted before scheduling its first task there will be no wake.
    /// Reconcile again while active until the grace period ends or iOS delivers the remaining events.
    public func resumeShares() async {
        guard let shareInbox else { return }
        while !Task.isCancelled {
            await receiveShares()
            guard shareInbox.pending().contains(where: { store.account($0.context) != nil }) else { return }
            do { try await Task.sleep(for: .seconds(5)) } catch { return }
        }
    }

    private func receiveShares(finished: String? = nil) async {
        guard let receiver else { return }
        for post in await receiver.receive(finished: finished) {
            if post.isUnsent {
                await ShareNotice.show(post.draft.id)
            } else if let key = post.key {
                run(key)
            }
        }
        for id in await receiver.takeFailures() { await ShareNotice.show(id) }
    }

    @MainActor public func handleEvents(identifier: String, completion: @escaping () -> Void) {
        if let key = ShareInbox.key(for: identifier), let shareInbox {
            shareCompletions[key] = completion
            shareSessions[key] = shareInbox.session(
                identifier: identifier,
                finished: {
                    self.shareSessions[key] = nil
                    if let callback = self.shareCompletions.removeValue(forKey: key) {
                        self.finishTransfers(share: key, completion: callback)
                    }
                })
            return
        }
        guard uploads.configuration.identifier == identifier else {
            completion()
            return
        }
        delegate.whenFinished { self.finishTransfers(share: nil, completion: completion) }
        start()
    }

    @MainActor private func finishTransfers(share: String?, completion: @escaping () -> Void) {
        Task { @MainActor in
            // Once UIKit takes its snapshot it can suspend us. Ask for time to poll getMedia
            // and publish, without holding the session's completion handler across the network.
            let end = await self.accounts.backgroundTime.begin("Finish posting media") {}
            defer { end() }
            if let share { await receiveShares(finished: share) }
            completion()
            self.start()
            let limit = ContinuousClock.now.advanced(by: .seconds(20))
            while ContinuousClock.now < limit && self.workers.withLock({ !$0.isEmpty }) {
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
    }

    public func draft(replyTo: String?, in context: ReaderContext) throws -> PostDraft? {
        try draft(target: replyTo ?? "", in: context)
    }

    public func draft(target: String, in context: ReaderContext) throws -> PostDraft? {
        try store.writer.read { db in
            try StoredPost.read(
                db, where: "context = ? AND target = ? AND sendKey IS NULL",
                [context.key, target]
            ).first?.draft
        }
    }

    public func hasWork(in context: ReaderContext) throws -> Bool {
        if try accounts.hasSocialWork(context) { return true }
        if shareInbox?.pending().contains(where: { $0.context == context }) == true { return true }
        return try store.writer.read { db in
            try StoredPost.read(db, where: "context = ?", [context.key]).contains { post in
                post.key != nil || !post.draft.text.isEmpty || !post.draft.spoilerText.isEmpty
                    || !post.draft.media.isEmpty || post.draft.article != nil || post.draft.poll != nil
            }
        }
    }

    public func save(_ draft: PostDraft, in context: ReaderContext) throws {
        _ = try store.save(draft, in: context, sending: false)
    }

    public func send(_ draft: PostDraft, in context: ReaderContext) throws {
        if let key = try store.save(draft, in: context, sending: true) { run(key) }
    }

    @concurrent public func uploadCover(_ media: DraftMedia, draftID: String, in context: ReaderContext) async throws
        -> String
    {
        guard let account = store.account(context), !account.needsSignIn, UUID(uuidString: media.id) != nil,
            let saved = try await store.writer.read({ db in
                try StoredPost.read(db, where: "context = ? AND id = ? AND sendKey IS NULL", [context.key, draftID])
                    .first
            }), saved.draft.media.contains(where: { $0.id == media.id }), saved.draft.article != nil
        else { throw CancellationError() }
        return try await accounts.postingClient(for: account).uploadArticleImage(media, body: store.file(media.id))
    }

    public func recover(_ id: String, in context: ReaderContext) throws -> PostDraft {
        let draft = try store.recover(id, in: context)
        if shareInbox != nil { ShareNotice.clear([id]) }
        return draft
    }

    public func retry(_ id: String, in context: ReaderContext) throws {
        if let key = try store.retry(id, in: context) {
            if shareInbox != nil { ShareNotice.clear([id]) }
            run(key)
        }
    }

    public func cancel(_ id: String, in context: ReaderContext) throws {
        if let key = try store.cancel(id, in: context) { cancel([key]) }
    }

    public func discard(_ id: String, in context: ReaderContext) throws {
        cancel(try store.remove(in: context, id: id))
    }

    func forget(_ context: ReaderContext) async {
        await receiver?.forget(context)
        if let keys = try? store.remove(in: context) { await cancel(keys).value }
    }

    /// Stops the workers of `keys` before it returns, so that a retry right after it starts a worker of its own. The
    /// task it returns ends when they and their transfers have ended.
    @discardableResult
    private func cancel(_ keys: [String]) -> Task<Void, Never> {
        let jobs = workers.withLock { tasks in keys.compactMap { tasks[$0]?.task } }
        for job in jobs { job.cancel() }
        return Task {
            guard !keys.isEmpty else { return }
            for task in await uploads.allTasks {
                if let name = task.taskDescription, keys.contains(where: { name.hasPrefix($0 + ".") }) {
                    task.cancel()
                }
            }
            for job in jobs { await job.value }
        }
    }

    @concurrent public func stage(_ url: URL, mimeType: String, in context: ReaderContext) async throws -> DraftMedia {
        guard let account = store.account(context), !account.needsSignIn else { throw AuthenticationError.signedOut }
        let media = DraftMedia(id: UUID().uuidString, name: url.lastPathComponent, mimeType: mimeType)
        let destination = store.file(media.id)
        do {
            try APIClient.stageUpload(media, from: url, to: destination)
            try store.register(media, in: context)
            return media
        } catch {
            try? FileManager.default.removeItem(at: destination)
            throw error
        }
    }

    @concurrent public func copy(of media: DraftMedia) async throws -> URL {
        let file = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
            .appendingPathExtension(URL(filePath: media.name).pathExtension)
        do {
            try APIClient.unstageUpload(media, from: store.file(media.id), to: file)
            return file
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
    }

    public func observe(in context: ReaderContext) -> AsyncThrowingStream<[QueuedPost], any Error> {
        store.observe(in: context)
    }

    /// One worker sends a post. A post that goes on after it was canceled waits for the worker that is ending.
    private func run(_ key: String) {
        workers.withLock { tasks in
            let previous = tasks[key]
            if let previous, !previous.task.isCancelled { return }
            let id = UUID()
            let task = Task {
                await previous?.task.value
                await deliver(key)
                workers.withLock { if $0[key]?.id == id { $0[key] = nil } }
            }
            tasks[key] = Worker(id: id, task: task)
        }
    }

    private func deliver(_ key: String) async {
        while !Task.isCancelled {
            do {
                guard
                    let post = try await store.writer.read({ db in
                        try StoredPost.read(db, where: "sendKey = ?", [key]).first
                    }), let deadline = post.deadline
                else { return }
                if post.isUnsent || post.expired(at: .now) {
                    let signedOut = store.account(post.context)?.needsSignIn == true
                    if !post.isUnsent { try store.update(key) { $0.stop(signedOut ? .signIn : .unconfirmed) } }
                    if post.fromShare == true { await ShareNotice.show(post.draft.id) }
                    for task in await uploads.allTasks where task.taskDescription?.hasPrefix(key + ".") == true {
                        task.cancel()
                    }
                    return
                }
                if let next = post.nextAttempt, next > .now {
                    try await Task.sleep(for: .seconds(max(0, min(next, deadline).timeIntervalSinceNow)))
                    continue
                }
                guard let account = store.account(post.context), !account.needsSignIn else {
                    try await Task.sleep(for: .seconds(5))
                    continue
                }
                let client = accounts.postingClient(for: account)
                if let uploadKey = post.uploadKey {
                    try await upload(post, key: uploadKey, client: client, account: account)
                    try await store.waitForUpload(post, until: deadline)
                    continue
                }
                if try await publish(post, key: key, client: client, account: account) { return }
                try await Task.sleep(for: .seconds(2))
            } catch {
                if Task.isCancelled { return }
                do {
                    try store.update(key) { $0.failed(error, now: .now) }
                } catch {
                    try? await Task.sleep(for: .seconds(5))
                }
            }
        }
    }

    private func upload(_ post: StoredPost, key: String, client: APIClient, account: SignedInAccount) async throws {
        // Cover the handoff if the user leaves as soon as they press Post. The transfer itself
        // belongs to the background session, which does not need this grant.
        let end = await accounts.backgroundTime.begin("Start media upload") {}
        defer { end() }
        if await uploads.allTasks.contains(where: { $0.taskDescription == key }) { return }
        if post.refreshToken { _ = try await accounts.tokens(of: account).refresh() }
        let media = post.draft.media[post.uploaded.count]
        let request = try await client.uploadRequest(for: media, key: key)
        try Task.checkCancellation()
        let current = try await store.writer.read { db in
            try StoredPost.read(db, where: "id = ?", [post.draft.id]).first
        }
        guard current == post, !post.expired(at: .now), store.account(post.context)?.needsSignIn == false
        else { return }
        let file = store.file(media.id)
        guard FileManager.default.fileExists(atPath: file.path(percentEncoded: false)) else {
            throw AttachmentProblem.missing
        }
        let task = uploads.uploadTask(with: request, fromFile: file)
        task.taskDescription = key
        task.resume()
    }

    private func publish(_ post: StoredPost, key: String, client: APIClient, account: SignedInAccount) async throws
        -> Bool
    {
        for id in post.uploaded {
            do {
                guard try await client.mediaIsReady(id) else { return false }
            } catch TimelineLoadError.invalidAnswer {
                throw AttachmentProblem.failed
            } catch TimelineLoadError.notFound {
                throw AttachmentProblem.failed
            }
        }
        try Task.checkCancellation()
        guard !post.expired(at: .now), store.account(post.context)?.needsSignIn == false else { return false }
        let page: PostPage
        if let delivery = post.draft.delivery {
            guard post.draft.eventID == nil, post.draft.editingArticleID == nil else {
                throw TimelineLoadError.invalidAnswer
            }
            let id: String
            if let saved = post.savedServerID {
                id = saved
            } else {
                id = try await client.saveDraft(post.draft, mediaIDs: post.uploaded, key: key + ".draft")
                try store.update(key) { $0.savedServerID = id }
            }
            try Task.checkCancellation()
            guard !post.expired(at: .now), store.account(post.context)?.needsSignIn == false else { return false }
            switch delivery {
            case .save, .schedule:
                if case .schedule(let date) = delivery {
                    try await client.scheduleDraft(id, at: date, key: key)
                }
                _ = try store.remove(in: post.context, id: post.draft.id, matching: key)
                return true
            case .publish:
                page = try await client.publishDraft(id, key: key)
            }
        } else if let event = post.draft.eventID {
            page = try await client.postToBoard(event, draft: post.draft, mediaIDs: post.uploaded, key: key)
        } else if post.draft.article != nil {
            page = try await client.publishArticle(post.draft, mediaIDs: post.uploaded, key: key)
        } else {
            page = try await client.createStatus(post.draft, mediaIDs: post.uploaded, key: key)
        }
        if let sync = accounts.sync(of: account) {
            if post.draft.eventID == nil {
                if post.draft.editingArticleID == nil {
                    try? await sync.addOwn(page, in: post.context)
                } else {
                    try? await sync.apply(.edit(page), to: .home, in: post.context)
                }
            }
            if let parent = post.draft.replyTo {
                try? await sync.addReply(page, in: post.context)
                try? await sync.refreshThread(of: parent, in: post.context)
            }
        }
        _ = try store.remove(in: post.context, id: post.draft.id, matching: key)
        if post.draft.isNewMessage, let id = page.entryIDs.first {
            let message = DeliveredMessage(context: post.context, draftID: post.draft.id, postID: id)
            await MainActor.run {
                NotificationCenter.default.post(name: DeliveredMessage.notification, object: message)
            }
        }
        return true
    }
}

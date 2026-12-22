import Domain
import Foundation
import Synchronization

public enum ShareResult: Sendable, Equatable {
    case posted
    case uploading
    case unsent
}

/// The extension owns one delivery while its sheet is visible. No account is inferred from an app window.
public final class ShareDelivery: Sendable {
    private let inbox: ShareInbox
    private let directory: AccountDirectory
    private let credentials: CredentialStore
    private let lease: RefreshLease
    private let session: URLSession
    private let finishInExtension: Bool
    private let visible = Mutex(true)

    public init(
        inbox: ShareInbox = ShareInbox(), directory: AccountDirectory = AccountDirectory(),
        credentials: CredentialStore = CredentialStore(), lease: RefreshLease = RefreshLease(),
        session: URLSession = .shared, finishInExtension: Bool = true
    ) {
        self.inbox = inbox
        self.directory = directory
        self.credentials = credentials
        self.lease = lease
        self.session = session
        self.finishInExtension = finishInExtension
    }

    public func accounts() -> [SignedInAccount] {
        directory.load().filter { !$0.needsSignIn && (try? credentials.credential(of: $0.id)) != nil }
    }

    /// Called inside the item provider's callback, before iOS deletes the temporary file.
    public func stage(_ url: URL, mimeType: String) throws -> DraftMedia {
        guard visible.withLock({ $0 }), url.isFileURL else { throw CancellationError() }
        try inbox.prepare()
        let media = DraftMedia(id: UUID().uuidString, name: url.lastPathComponent, mimeType: mimeType)
        do {
            try APIClient.stageUpload(media, from: url, to: inbox.file(media))
            guard visible.withLock({ $0 }) else { throw CancellationError() }
            return media
        } catch {
            discard(media)
            throw error
        }
    }

    public func discard(_ media: DraftMedia) {
        guard UUID(uuidString: media.id) != nil else { return }
        try? FileManager.default.removeItem(at: inbox.file(media))
    }

    public func stop() { visible.withLock { $0 = false } }

    @concurrent public func prepare(_ link: SharedLink, as account: SignedInAccount) async throws -> PostDraft {
        let defaults = account.postingDefaults ?? PostingDefaults(visibility: .private)
        return try await client(for: account).sharedDraft(link, as: account, defaults: defaults)
    }

    @concurrent public func post(_ id: String, as account: SignedInAccount) async throws -> TimelineItem? {
        try await client(for: account).post(id: id).items.first
    }

    private func client(for account: SignedInAccount) throws -> APIClient {
        guard visible.withLock({ $0 }), accounts().contains(where: { $0.id == account.id }) else {
            throw AuthenticationError.signedOut
        }
        let tokens = TokenRefresher(
            key: account.id, store: credentials, lease: lease, session: session,
            backgroundTime: Self.activity, canRefresh: { [weak self] in self?.visible.withLock { $0 } == true })
        return APIClient(origin: account.origin, session: session, tokens: tokens)
    }

    @concurrent public func send(_ draft: PostDraft, as account: SignedInAccount) async throws -> ShareResult {
        try Task.checkCancellation()
        guard visible.withLock({ $0 }), accounts().contains(where: { $0.context == account.context })
        else { throw AuthenticationError.signedOut }
        let post = SharedPost(context: account.context, draft: draft)
        try inbox.submit(post)
        let tokens = TokenRefresher(
            key: account.id, store: credentials, lease: lease, session: session,
            backgroundTime: Self.activity, canRefresh: { [weak self] in self?.visible.withLock { $0 } == true })
        let client = APIClient(origin: account.origin, session: session, tokens: tokens)
        do {
            if draft.media.isEmpty {
                _ = try await client.createStatus(draft, mediaIDs: [], key: post.key)
                inbox.remove(post)
                return .posted
            }
            let token = try await tokens.accessToken()
            let mediaClient = APIClient(origin: account.origin, session: session, tokens: FixedAccessToken(token))
            var requests: [URLRequest] = []
            for (index, media) in draft.media.enumerated() {
                requests.append(try await mediaClient.uploadRequest(for: media, key: post.uploadKey(index)))
            }
            guard visible.withLock({ $0 }), accounts().contains(where: { $0.context == account.context })
            else { throw AuthenticationError.signedOut }
            let transfers = inbox.session(
                identifier: post.sessionIdentifier,
                ready: { [self] post, ids in
                    if finishInExtension { await finish(post, mediaIDs: ids, client: mediaClient) }
                })
            for (index, request) in requests.enumerated() {
                let task = transfers.uploadTask(with: request, fromFile: inbox.file(draft.media[index]))
                task.taskDescription = post.uploadKey(index)
                task.resume()
            }
            transfers.finishTasksAndInvalidate()
            return .uploading
        } catch {
            guard directory.load().contains(where: { $0.context == account.context }) else {
                inbox.remove(post, keepingMedia: true)
                throw AuthenticationError.signedOut
            }
            inbox.fail(post)
            await ShareNotice.show(post.draft.id)
            return .unsent
        }
    }

    /// A small upload can finish before the host dismisses this process. In that case there may
    /// be no wake for the app. Use the already issued token, never refresh it after the sheet closes.
    private func finish(_ post: SharedPost, mediaIDs: [String], client: APIClient) async {
        let expired = Mutex(false)
        let end = await Self.activity.begin("Finish shared post") { expired.withLock { $0 = true } }
        defer { end() }
        do {
            func canFinish() -> Bool {
                post.deadline > .now && !expired.withLock({ $0 })
                    && inbox.pending().contains(where: { $0.key == post.key })
                    && accounts().contains(where: { $0.context == post.context })
            }
            while canFinish() {
                var ready = true
                for id in mediaIDs {
                    if try await !client.mediaIsReady(id) {
                        ready = false
                        break
                    }
                }
                if ready {
                    guard canFinish() else { return }
                    _ = try await client.createStatus(post.draft, mediaIDs: mediaIDs, key: post.key)
                    inbox.remove(post)
                    return
                }
                try await Task.sleep(for: .seconds(1))
            }
        } catch {
            guard inbox.pending().contains(where: { $0.key == post.key }) else { return }
            inbox.fail(post)
            await ShareNotice.show(post.draft.id)
        }
    }

    /// Keep the system's synchronous activity block open for the asynchronous lease and refresh.
    /// Expiration can be the first callback or arrive concurrently with the grant.
    private static let activity = BackgroundTime { reason, expired in
        let finished = DispatchSemaphore(value: 0)
        let started = Mutex(false)
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            ProcessInfo.processInfo.performExpiringActivity(withReason: reason) { isExpiring in
                if isExpiring { expired() }
                let first = started.withLock { value in
                    defer { value = true }
                    return !value
                }
                if first { continuation.resume() }
                if !isExpiring && first { finished.wait() }
            }
        }
        return { finished.signal() }
    }
}

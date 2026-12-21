import Domain
import Foundation
import Synchronization

extension ShareInbox {
    /// The app must use the extension's exact session identifier and group when iOS delivers completion events.
    public func session(
        identifier: String,
        ready: (@Sendable (SharedPost, [String]) async -> Void)? = nil,
        finished: (@MainActor @Sendable () -> Void)? = nil
    ) -> URLSession {
        let configuration = URLSessionConfiguration.background(withIdentifier: identifier)
        configuration.sharedContainerIdentifier = appGroup
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.httpShouldSetCookies = false
        configuration.timeoutIntervalForResource = 24 * 3600
        let delegate = ShareUploads(inbox: self, ready: ready, finished: finished)
        return URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
    }
}

/// Either process can receive these callbacks. The session uses a serial delegate queue. Each completion writes
/// only its own result, independent of the order in which the uploads finish.
private final class ShareUploads: NSObject, URLSessionDataDelegate {
    private let inbox: ShareInbox
    private let ready: (@Sendable (SharedPost, [String]) async -> Void)?
    private let finished: (@MainActor @Sendable () -> Void)?
    private let bodies = Mutex([Int: Data]())

    init(
        inbox: ShareInbox, ready: (@Sendable (SharedPost, [String]) async -> Void)?,
        finished: (@MainActor @Sendable () -> Void)?
    ) {
        self.inbox = inbox
        self.ready = ready
        self.finished = finished
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        bodies.withLock { bodies in
            if (bodies[dataTask.taskIdentifier]?.count ?? 0) < 1024 * 1024 {
                bodies[dataTask.taskIdentifier, default: Data()].append(data)
            }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        let data = bodies.withLock { $0.removeValue(forKey: task.taskIdentifier) } ?? Data()
        guard let identifier = session.configuration.identifier, let key = ShareInbox.key(for: identifier),
            let post = inbox.pending().first(where: { $0.key == key }), let upload = task.taskDescription,
            post.draft.media.indices.contains(where: { post.uploadKey($0) == upload })
        else { return }
        do {
            guard error == nil, let response = task.response as? HTTPURLResponse else {
                throw TimelineLoadError.unreachable
            }
            let id = try APIClient.uploadedMediaID(response: response, data: data)
            try inbox.completed(upload, mediaID: id)
            if let ready {
                let ids = inbox.uploaded(post)
                if ids.count == post.draft.media.count { Task { await ready(post, ids) } }
            }
        } catch TimelineLoadError.problem(_, 401) {
            // The app can refresh under the lease and retry this upload using its original key.
        } catch {
            inbox.fail(post)
            if finished == nil { Task { await ShareNotice.show(post.draft.id) } }
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        guard let finished else { return }
        session.finishTasksAndInvalidate()
        Task { @MainActor in finished() }
    }
}

import API
import Domain
import Foundation
import Synchronization

/// The task description is the idempotency key of the file. No continuation has to survive a relaunch.
/// Delegate callbacks run on the session's serial delegate queue. Commit before acknowledging the events.
final class UploadDelegate: NSObject, URLSessionDataDelegate {
    let store: PostingStore
    private let bodies = Mutex([Int: Data]())
    @MainActor private var completion: (() -> Void)?
    @MainActor private var finished = false

    /// Reattaching at launch can deliver events before the app delegate has handed over its closure.
    @MainActor func whenFinished(_ callback: @escaping () -> Void) {
        if finished {
            finished = false
            callback()
        } else {
            completion = callback
        }
    }

    init(store: PostingStore) {
        self.store = store
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        bodies.withLock { bodies in
            if (bodies[dataTask.taskIdentifier]?.count ?? 0) < 1024 * 1024 {
                bodies[dataTask.taskIdentifier, default: Data()].append(data)
            }
        }
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64,
        totalBytesExpectedToSend: Int64
    ) {
        guard let identifier = task.taskDescription, totalBytesExpectedToSend > 0 else { return }
        store.progress.report(Double(totalBytesSent) / Double(totalBytesExpectedToSend), of: identifier)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        let data = bodies.withLock { $0.removeValue(forKey: task.taskIdentifier) } ?? Data()
        guard let identifier = task.taskDescription, let key = identifier.split(separator: ".").first else { return }
        defer { store.progress.forget(identifier) }
        try? store.update(String(key)) { post in
            guard post.uploadKey == identifier else { return }
            do {
                guard error == nil, let response = task.response as? HTTPURLResponse else {
                    throw TimelineLoadError.unreachable
                }
                if response.statusCode == 401, !post.refreshToken {
                    post.refreshToken = true
                    return
                }
                let id = try APIClient.uploadedMediaID(response: response, data: data)
                post.uploaded.append(id)
                post.failures = 0
                post.refreshToken = false
                post.nextAttempt = nil
                post.reason = nil
            } catch {
                post.failed(error, now: .now)
            }
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        Task { @MainActor in
            guard let callback = completion else {
                finished = true
                return
            }
            completion = nil
            callback()
        }
    }
}

extension StoredPost {
    var uploadKey: String? {
        guard let key, uploaded.count < draft.media.count else { return nil }
        return "\(key).\(uploaded.count)"
    }
}

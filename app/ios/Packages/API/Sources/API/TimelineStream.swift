// Server-sent events for the signed-in reader (ADR-0003 §3, ADR-0008 §4).
import Domain
import Foundation
import GeneratedAPI
import Synchronization

public enum TimelineEvent: Sendable {
    /// An open stream replays nothing. What was missed before it is between the latest page and the events that follow.
    case connected
    case update(PostPage)
    case edit(PostPage)
    case delete(String)
    case notification(ServerNotification)
    case notificationsRead(NotificationMarker)
    case social(SocialFeed, SocialPage)
    case refresh(SocialRefresh)
}

extension APIClient {
    /// Reads each event in order until cancelled, backing off and reopening after a lost connection.
    /// A public timeline switched off on the server throws ``TimelineLoadError/notFound``.
    public func stream(
        _ timeline: PublicTimeline, receive: @Sendable (TimelineEvent) async throws -> Void
    ) async throws {
        let base = Self.baseURL(of: origin).appending(path: "streaming")
        let url = timeline == .home ? base : base.appending(path: "timelines").appending(component: timeline.rawValue)
        try await streamFrames(url, allowMissing: timeline != .home) { frame in
            if let frame {
                if let event = try frame.event() { try await receive(event) }
            } else {
                try await receive(.connected)
            }
        }
    }

    public func voiceStream(
        _ id: String, session: String, receive: @escaping @Sendable (VoiceEvent) async throws -> Void
    ) async throws {
        guard UUID(uuidString: id) != nil else { throw TimelineLoadError.invalidAnswer }
        let url = Self.baseURL(of: origin).appending(path: "voice/rooms").appending(component: id)
            .appending(path: "stream").appending(queryItems: [URLQueryItem(name: "session", value: session)])
        try await streamFrames(
            url, allowMissing: true, interrupted: { try await receive(.interrupted) },
            receive: { frame in
                guard let event = try frame?.voiceEvent() else { return }
                try await receive(event)
                if case .closed = event { throw CancellationError() }
            })
    }

    private func streamFrames(
        _ url: URL, allowMissing: Bool, interrupted: @Sendable () async throws -> Void = {},
        receive: @Sendable (TimelineStreamFrame?) async throws -> Void
    ) async throws {
        guard let tokens else { throw AuthenticationError.signedOut }
        var attempt = 0
        while true {
            try Task.checkCancellation()
            let start = ContinuousClock.now
            var status = 0
            var retryAfter: String?
            do {
                var token = try await tokens.accessToken()
                for refresh in [false, true] {
                    try Task.checkCancellation()
                    var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
                    request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
                    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    let (bytes, response) = try await session.bytes(for: request, delegate: RejectRedirects())
                    defer { bytes.task.cancel() }
                    guard let http = response as? HTTPURLResponse else { throw TimelineLoadError.invalidAnswer }
                    status = http.statusCode
                    switch status {
                    case 200:
                        guard http.mimeType == "text/event-stream" else { throw TimelineLoadError.invalidAnswer }
                        try await readStream(bytes, receive: receive)
                    case 401:
                        guard !refresh else { throw AuthenticationError.signInAgain }
                        token = try await tokens.accessToken(replacing: token)
                        continue
                    case 404 where allowMissing:
                        throw TimelineLoadError.notFound
                    case 429, 500...599:
                        retryAfter = http.value(forHTTPHeaderField: "Retry-After")
                    default:
                        throw TimelineLoadError.invalidAnswer
                    }
                    break
                }
            } catch OAuthError.rateLimited(let seconds), TimelineLoadError.rateLimited(let seconds) {
                // The refresh of the credential or the gap after a reconnect can also hit the limit.
                status = 429
                retryAfter = seconds.map(String.init)
            } catch TimelineLoadError.problem(_, let code) where code >= 500 {
                status = code
            } catch OAuthError.unreachable, TimelineLoadError.unreachable, is URLError, is DecodingError,
                is StreamOverflow
            {
                // A connection or an event was lost. The next .connected repairs the gap.
            }
            try Task.checkCancellation()
            try await interrupted()
            if start.duration(to: .now) >= .seconds(60) { attempt = 0 }
            try await Task.sleep(
                for: TimelineStreamPolicy.delay(attempt: attempt, status: status, retryAfter: retryAfter))
            attempt += 1
        }
    }

    private func readStream(
        _ bytes: URLSession.AsyncBytes, receive: @Sendable (TimelineStreamFrame?) async throws -> Void
    ) async throws {
        let task = bytes.task
        let heartbeat = Mutex(ContinuousClock.now)
        // Read timeouts alone miss a broken heartbeat when other events keep arriving.
        let monitor = Task {
            while !Task.isCancelled {
                let elapsed = heartbeat.withLock { $0.duration(to: .now) }
                if TimelineStreamPolicy.expired(after: elapsed) {
                    task.cancel()
                    return
                }
                try await Task.sleep(for: .seconds(60) - elapsed)
            }
        }
        defer { monitor.cancel() }
        try await withTaskCancellationHandler {
            try await receive(nil)
            var parser = TimelineStreamParser()
            for try await byte in bytes {
                guard let frame = try parser.consume(byte) else { continue }
                try Task.checkCancellation()
                if frame.kind == "heartbeat" {
                    heartbeat.withLock { $0 = .now }
                } else {
                    try await receive(frame)
                }
            }
        } onCancel: {
            task.cancel()
        }
    }
}

/// Never follow another URL with a bearer token.
final class RejectRedirects: NSObject, URLSessionTaskDelegate, Sendable {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        // Swift 6.4.2 crashes while emitting the Objective-C thunk for the async delegate method.
        completionHandler(nil)
    }
}

package enum TimelineStreamPolicy {
    package static func expired(after elapsed: Duration) -> Bool {
        elapsed >= .seconds(60)
    }

    package static func delay(attempt: Int, status: Int, retryAfter: String?) -> Duration {
        let base = 1_000 << min(attempt, 5)
        let jitter = Duration.milliseconds(Int.random(in: 0..<(base / 2)))
        let minimum = (status == 429 || status == 503) ? Int(retryAfter ?? "") ?? 0 : 0
        return max(.milliseconds(base), .seconds(minimum)) + jitter
    }
}

package struct TimelineStreamFrame {
    // The timeline classifies unfamiliar events as unknown. Voice needs the original SSE name.
    fileprivate let eventName: String
    package let kind: String
    package let data: Data

    package func voiceEvent() throws -> VoiceEvent? {
        switch eventName {
        case "state":
            return .state(RoomInfo(try makeDecoder().decode(Components.Schemas.VoiceRoom.self, from: data)))
        case "signal": return .signal(String(decoding: data, as: UTF8.self))
        case "muted": return .muted
        case "ended": return .closed(.ended)
        case "removed":
            let end = try? JSONDecoder().decode(Components.Schemas.VoiceStreamEnd.self, from: data)
            return .closed(end?.reason == .roomEnded ? .ended : .removed)
        case "replaced": return .closed(.replaced)
        case "mic":
            let value = try JSONDecoder().decode(Components.Schemas.VoiceStreamMic.self, from: data)
            return .mic(value.participant, value.on)
        case "reaction":
            let value = try JSONDecoder().decode(Components.Schemas.VoiceStreamReaction.self, from: data)
            return .reaction(value.participant, value.emoji)
        default: return nil
        }
    }

    package func event() throws -> TimelineEvent? {
        struct Deletion: Decodable { let id: String }
        struct ListUpdate: Decodable {
            let listID: String
            let status: Components.Schemas.Status
            enum CodingKeys: String, CodingKey {
                case listID = "list_id"
                case status
            }
        }
        switch eventName {
        case "list_update":
            let update = try makeDecoder().decode(ListUpdate.self, from: data)
            return .social(.list(update.listID), SocialPage(PostPage(status: update.status)))
        case "conversation":
            let value = try makeDecoder().decode(Components.Schemas.Conversation.self, from: data)
            return .social(.conversations, SocialPage(entries: [.conversation(try Conversation(value))]))
        case "notification_requests": return .refresh(.notificationRequests)
        case "announcement", "announcement_removed": return .refresh(.announcements)
        case "notification": return .notification(try ServerNotification(decodingJSON: data))
        case "notifications_read":
            return .notificationsRead(try JSONDecoder().decode(NotificationMarker.self, from: data))
        case "update": return .update(try PostPage(decodingStatusJSON: data))
        case "status_update": return .edit(try PostPage(decodingStatusJSON: data))
        case "delete": return .delete(try JSONDecoder().decode(Deletion.self, from: data).id)
        default: return nil
        }
    }
}

private struct StreamOverflow: Error {}

/// Assemble UTF-8 lines across packet boundaries. A blank line dispatches an event.
/// Ignore id and retry fields. The server has no replay and the reader owns its backoff.
package struct TimelineStreamParser {
    private var line: [UInt8] = []
    private var previousCR = false
    private var firstLine = true
    private var name = ""
    private var data = Data()
    // Bound both incomplete lines and multiline events, as on Android.
    private static let maximumSize = 4 * 1_024 * 1_024

    package init() {}

    package mutating func consume(_ byte: UInt8) throws -> TimelineStreamFrame? {
        let skip = previousCR && byte == 10
        previousCR = byte == 13
        if skip { return nil }
        guard previousCR || byte == 10 else {
            guard line.count < Self.maximumSize else { throw StreamOverflow() }
            line.append(byte)
            return nil
        }
        var text = String(decoding: line, as: UTF8.self)
        line.removeAll(keepingCapacity: true)
        if firstLine && text.first == "\u{FEFF}" { text.removeFirst() }
        firstLine = false
        if text.isEmpty {
            defer {
                name = ""
                data = Data()
            }
            guard !data.isEmpty else { return nil }
            data.removeLast()
            let kind =
                [
                    "update", "status_update", "delete", "notification", "notifications_read", "list_update",
                    "conversation", "notification_requests", "announcement", "announcement_removed",
                ].contains(name)
                ? name : "unknown"
            return TimelineStreamFrame(eventName: name, kind: kind, data: data)
        }
        let parts = text.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
        var value = parts.count == 2 ? parts[1] : ""
        if value.first == " " { value.removeFirst() }
        switch parts[0] {
        case "" where value == "heartbeat": return TimelineStreamFrame(eventName: "", kind: "heartbeat", data: Data())
        case "event": name = String(value)
        case "data":
            guard data.count + value.utf8.count < Self.maximumSize else { throw StreamOverflow() }
            data.append(contentsOf: value.utf8)
            data.append(10)
        default: break
        }
        return nil
    }
}

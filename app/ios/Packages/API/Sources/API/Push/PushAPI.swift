import Domain
import Foundation
import GeneratedAPI

/// Web Push is attached to a grant and survives token refresh.
public struct PushSubscription: Sendable {
    static let alerts: [Components.Schemas.NotificationType] = [.mention, .favourite, .boost, .follow]
    public let endpoint: String
    public let serverKey: String

    init(_ value: Components.Schemas.PushSubscription) {
        endpoint = value.endpoint
        serverKey = value.serverKey
    }
}

extension APIClient {
    public func notification(_ id: String) async throws -> ServerNotification {
        do {
            switch try await generated.getNotification(path: .init(id: id)) {
            case .ok(let response): return ServerNotification(try response.body.json)
            case .default(let status, let response): throw Self.timelineError(status: status, response)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    public func pushServerKey() async throws -> String? {
        switch try await generated.getInstance() {
        case .ok(let response): return try response.body.json.pushServerKey
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func pushSubscription() async throws -> PushSubscription? {
        switch try await generated.getPushSubscription() {
        case .ok(let response): return PushSubscription(try response.body.json)
        case .default(404, _): return nil
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func subscribe(endpoint: String, keys: WebPushKeys) async throws -> PushSubscription {
        let request = Components.Schemas.PushSubscriptionRequest(
            endpoint: endpoint, keys: .init(p256dh: keys.p256dh, auth: keys.auth),
            alerts: PushSubscription.alerts)
        switch try await generated.putPushSubscription(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(request))
        {
        case .ok(let response): return PushSubscription(try response.body.json)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func unsubscribe() async throws {
        switch try await generated.deletePushSubscription(headers: .init(idempotencyKey: UUID().uuidString)) {
        case .noContent, .default(404, _): return
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }
}

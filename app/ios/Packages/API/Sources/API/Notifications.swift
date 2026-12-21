import Domain
import Foundation
import GeneratedAPI

/// One notification as it arrives over either the list operation or the account stream.
/// A status includes the records of its author and, for a boost, the underlying post.
public struct ServerNotification: Sendable {
    public let id: String
    public let kind: String
    public let createdAt: Date
    public let isRead: Bool
    public let account: Account?
    public let status: PostPage?

    public init(
        id: String, kind: String, createdAt: Date, isRead: Bool, account: Account? = nil, status: PostPage? = nil
    ) {
        self.id = id
        self.kind = kind
        self.createdAt = createdAt
        self.isRead = isRead
        self.account = account
        self.status = status
    }
}

public struct NotificationPage: Sendable {
    public let items: [ServerNotification]
    public let nextCursor: String?

    public init(items: [ServerNotification], nextCursor: String?) {
        self.items = items
        self.nextCursor = nextCursor
    }
}

/// The stream also gives the ID of a notification marked read on its own, past the marker.
public struct NotificationMarker: Sendable, Decodable {
    public let lastReadID: String?
    public let unreadCount: Int
    public let id: String?

    public init(lastReadID: String? = nil, unreadCount: Int, id: String? = nil) {
        self.lastReadID = lastReadID
        self.unreadCount = unreadCount
        self.id = id
    }

    enum CodingKeys: String, CodingKey {
        case id
        case lastReadID = "last_read_id"
        case unreadCount = "unread_count"
    }
}

extension ServerNotification {
    package init(_ item: Components.Schemas.Notification) {
        self.init(
            id: item.id, kind: item._type.rawValue, createdAt: item.createdAt, isRead: item.read,
            account: item.account.map { Account($0) }, status: item.status.map { PostPage(status: $0) })
    }

    package init(decodingJSON data: Data) throws {
        self.init(try makeDecoder().decode(Components.Schemas.Notification.self, from: data))
    }
}

extension APIClient {
    public func notifications(cursor: String? = nil) async throws -> NotificationPage {
        do {
            switch try await generated.listNotifications(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return NotificationPage(
                    items: page.value2.items.map { ServerNotification($0) }, nextCursor: page.value1.nextCursor)
            case .default(let status, let response):
                throw Self.timelineError(status: status, response)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    public func notificationMarker() async throws -> NotificationMarker {
        do {
            switch try await generated.getNotificationMarker() {
            case .ok(let response):
                let marker = try response.body.json
                return NotificationMarker(lastReadID: marker.lastReadId, unreadCount: Int(clamping: marker.unreadCount))
            case .default(let status, let response):
                throw Self.timelineError(status: status, response)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    public func readNotification(_ id: String) async throws {
        do {
            switch try await generated.readNotification(
                path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString))
            {
            case .noContent: return
            case .default(let status, let response):
                throw Self.timelineError(status: status, response)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }
}

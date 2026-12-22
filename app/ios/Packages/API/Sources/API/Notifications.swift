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
    public let eventID: String?
    public let voiceRoomID: String?
    public let details: NotificationDetails

    public init(
        id: String, kind: String, createdAt: Date, isRead: Bool, account: Account? = nil, status: PostPage? = nil,
        eventID: String? = nil, voiceRoomID: String? = nil, details: NotificationDetails = .init()
    ) {
        self.id = id
        self.kind = kind
        self.createdAt = createdAt
        self.isRead = isRead
        self.account = account
        self.status = status
        self.eventID = eventID
        self.voiceRoomID = voiceRoomID
        self.details = details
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

/// The stream also gives the IDs of the notifications marked read past the marker, one alone or several together.
public struct NotificationMarker: Sendable, Decodable {
    public let lastReadID: String?
    public let unreadCount: Int
    public let id: String?
    public let ids: [String]?

    public init(lastReadID: String? = nil, unreadCount: Int, id: String? = nil, ids: [String]? = nil) {
        self.lastReadID = lastReadID
        self.unreadCount = unreadCount
        self.id = id
        self.ids = ids
    }

    enum CodingKeys: String, CodingKey {
        case id, ids
        case lastReadID = "last_read_id"
        case unreadCount = "unread_count"
    }
}

extension ServerNotification {
    package init(_ item: Components.Schemas.Notification) {
        self.init(
            id: item.id, kind: item._type.rawValue, createdAt: item.createdAt, isRead: item.read,
            account: item.account.map { Account($0) }, status: item.status.map { PostPage(status: $0) },
            eventID: item.eventId?.value1 ?? item.event?.id,
            voiceRoomID: item.voiceRoomId?.value1 ?? item.voiceRoom?.id,
            details: NotificationDetails(item))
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

extension APIClient {
    public func updateNotificationMarker(through id: String) async throws -> NotificationMarker {
        switch try await generated.updateNotificationMarker(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(.init(lastReadId: id)))
        {
        case .ok(let response):
            let marker = try response.body.json
            return NotificationMarker(lastReadID: marker.lastReadId, unreadCount: Int(clamping: marker.unreadCount))
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func dismissNotification(_ id: String) async throws {
        switch try await generated.dismissNotification(
            path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    /// Dismisses 100 notifications at most, all of them or none.
    public func dismissNotifications(_ ids: [String]) async throws {
        switch try await generated.dismissNotifications(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(.init(ids: ids)))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    /// Marks 100 notifications read at most, all of them or none.
    public func readNotifications(_ ids: [String]) async throws {
        switch try await generated.readNotifications(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(.init(ids: ids)))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func notificationRequestSummary() async throws -> (accounts: Int64, notifications: Int64) {
        switch try await generated.getNotificationRequestSummary() {
        case .ok(let response):
            let result = try response.body.json
            return (result.accountsCount, result.notificationsCount)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func notificationRequest(_ id: String) async throws -> AccountRequest {
        switch try await generated.getNotificationRequest(path: .init(id: id)) {
        case .ok(let response): return AccountRequest(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func requestedNotifications(_ id: String, cursor: String?) async throws -> ItemsPage<NotificationItem> {
        switch try await generated.listNotificationRequestNotifications(
            path: .init(id: id), query: .init(cursor: cursor))
        {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(
                page.value2.items.map {
                    let value = ServerNotification($0)
                    return NotificationItem(
                        id: value.id, kind: value.kind, createdAt: value.createdAt, isRead: value.isRead,
                        account: value.account,
                        status: value.status?.items.first, eventID: value.eventID, voiceRoomID: value.voiceRoomID,
                        details: value.details)
                }, cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

extension AccountRequest {
    package init(_ item: Components.Schemas.NotificationRequest) {
        self.init(
            id: item.id, account: Account(item.account),
            kind: item.lastNotification?._type.rawValue ?? "",
            count: item.notificationsCount,
            post: item.lastNotification?.status.flatMap { PostPage(status: $0).items.first })
    }
}

extension NotificationDetails {
    init(_ notification: Components.Schemas.Notification) {
        self.init()
        interactionID = notification.interactionRequestId?.value1
        reaction = notification.reaction.map { PostReaction($0) }
        subject = notification.reaction?.name ?? notification.event?.title ?? notification.voiceRoom?.name
        if let failure = notification.scheduledStatusFailure {
            draftID = failure.draftId.value1
            state = failure.reason.rawValue
            date = failure.publishAt
        } else if let item = notification.announcement {
            announcementID = item.id
            announcementRead = item.read
            announcement = PostContentParser.blocks(html: item.content, emojis: [])
            subject = item.title
        } else if let move = notification.accountMove {
            movedTo = move.target?.id
            subject = move.target?.acct
            state = move.outcome?.rawValue
        } else if let notice = notification.serviceClosure {
            state = notice.change?.rawValue
            date = notice.closesAt
            exportUntil = notice.exportUntil
        } else if let limit = notification.autoDeleteLimit {
            retentionDays = limit.maxAgeDays
            date = limit.enforceFrom
        } else if let action = notification.moderationAction {
            reference = action.id
            subject = action.kindLabel
            if let appeal = action.appeal {
                state = appeal.state.rawValue
                reason = appeal.decisionReason
            } else {
                reason = action.publicReason ?? action.reasonCategoryLabel
            }
            date = action.expiresAt
        } else if let appeal = notification.hookAppeal {
            reference = appeal.id
            state = appeal.state.rawValue
        } else if let loss = notification.relationshipSeverance {
            subject = loss.domain
            followersLost = loss.followersLost
            followingLost = loss.followingLost
        } else if let emoji = notification.customEmojiRequest {
            subject = emoji.shortcode
            reference = emoji.id
            state = emoji.state.rawValue
            reason = emoji.reason
        } else if let membership = notification.supporterSubscription {
            subject = membership.planName
            state = membership.state.rawValue
        } else if let report = notification.report {
            reference = report.id
            subject = report.comment
            state = report.state.rawValue
        } else {
            reference =
                notification.reportId?.value1 ?? notification.appealId?.value1 ?? notification.hookAppealId?.value1
                ?? notification.errorGroup?.groupId?.value1
        }
    }
}

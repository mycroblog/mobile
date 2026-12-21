import API
import Domain

public protocol NotificationSource: TimelineSource {
    func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage
    func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification
    func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker
    func updateNotificationMarker(through id: String, in context: ReaderContext) async throws -> NotificationMarker
    func dismissNotification(_ id: String, in context: ReaderContext) async throws
    func readNotification(_ id: String, in context: ReaderContext) async throws
}

extension RemoteTimelineSource: NotificationSource {
    public func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage {
        try await client(of: context).notifications(cursor: cursor)
    }

    public func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification {
        try await client(of: context).notification(id)
    }

    public func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker {
        try await client(of: context).notificationMarker()
    }

    public func updateNotificationMarker(through id: String, in context: ReaderContext) async throws
        -> NotificationMarker
    {
        try await client(of: context).updateNotificationMarker(through: id)
    }

    public func dismissNotification(_ id: String, in context: ReaderContext) async throws {
        try await client(of: context).dismissNotification(id)
    }

    public func readNotification(_ id: String, in context: ReaderContext) async throws {
        try await client(of: context).readNotification(id)
    }
}

extension TimelineSync {
    /// As for timelines, read through the first overlapping page and replace the whole range it covers.
    @concurrent public func refreshNotifications(in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            let existing = try await store.notificationIDs(in: context)
            let positions = Dictionary(uniqueKeysWithValues: existing.enumerated().map { ($1, $0) })
            var matched: Int?
            var items = [ServerNotification]()
            var cursor: String?
            var seen = Set<String>()
            for _ in 0..<Self.maxPagesToMeet {
                let page = try await source.notifications(in: context, cursor: cursor)
                for item in page.items where seen.insert(item.id).inserted {
                    items.append(item)
                    if let index = positions[item.id] { matched = max(matched ?? 0, index) }
                }
                cursor = page.nextCursor
                if existing.isEmpty || matched != nil || cursor == nil { break }
            }
            let marker = try await source.notificationMarker(in: context)
            try await store.writeNotifications(
                NotificationPage(items: items, nextCursor: cursor),
                at: .refresh(through: matched.map { existing[$0] }), marker: marker, in: context)
        }
    }

    @concurrent public func loadOlderNotifications(in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            guard let cursor = try await store.notificationCursor(in: context) else { return }
            let page = try await source.notifications(in: context, cursor: cursor)
            try await store.writeNotifications(page, at: .older, marker: nil, in: context)
        }
    }

    /// An old alert can refer to a page the list has never loaded. Keep that lookup out of the
    /// ordered list so it cannot introduce a false overlap or move the pagination cursor.
    @concurrent public func resolveNotification(_ id: String, in context: ReaderContext) async throws
        -> NotificationItem?
    {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return nil }
        if let item = try await store.notifications(in: context).items.first(where: { $0.id == id }) {
            return item
        }
        let item = try await source.notification(id, in: context)
        guard item.id == id else { throw TimelineLoadError.invalidAnswer }
        return NotificationItem(
            id: item.id, kind: item.kind, createdAt: item.createdAt, isRead: item.isRead,
            account: item.account, status: item.status?.items.first, eventID: item.eventID,
            voiceRoomID: item.voiceRoomID, details: item.details)
    }

    @concurrent public func markNotifications(through id: String, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            let marker = try await source.updateNotificationMarker(through: id, in: context)
            try await store.markNotifications(marker, in: context)
        }
    }

    @concurrent public func dismissNotification(_ id: String, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            try await source.dismissNotification(id, in: context)
            let marker = try await source.notificationMarker(in: context)
            try await store.removeNotification(id, marker: marker, in: context)
        }
    }

    /// Reading one notification never moves the shared marker. The server knows about unread pages and other clients.
    @concurrent public func readNotification(_ id: String, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            try await source.readNotification(id, in: context)
            let marker = try await source.notificationMarker(in: context)
            try await store.markNotifications(
                NotificationMarker(lastReadID: marker.lastReadID, unreadCount: marker.unreadCount, id: id),
                in: context)
        }
    }

    /// A server that refuses notification access must not stop the Home stream. A temporary failure
    /// follows the stream's usual reconnect and catch-up path. The tab reports its own refresh errors.
    func applyNotificationStream(_ item: ServerNotification? = nil, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        do {
            guard let item else {
                try await refreshNotifications(in: context)
                return
            }
            try await updates.run { [store] in
                let page = NotificationPage(items: [item], nextCursor: nil)
                let marker: NotificationMarker
                do {
                    marker = try await source.notificationMarker(in: context)
                } catch {
                    try Task.checkCancellation()
                    try await store.writeNotifications(page, at: .live, marker: nil, in: context)
                    throw error
                }
                try await store.writeNotifications(page, at: .live, marker: marker, in: context)
            }
        } catch TimelineLoadError.notFound, TimelineLoadError.invalidAnswer {
            return
        } catch TimelineLoadError.problem(_, let status) where status < 500 {
            return
        }
    }
}

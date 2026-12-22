import API
import Domain

public protocol NotificationSource: TimelineSource {
    func notifications(in context: ReaderContext, cursor: String?) async throws -> NotificationPage
    func notification(_ id: String, in context: ReaderContext) async throws -> ServerNotification
    func notificationMarker(in context: ReaderContext) async throws -> NotificationMarker
    func updateNotificationMarker(through id: String, in context: ReaderContext) async throws -> NotificationMarker
    func dismissNotification(_ id: String, in context: ReaderContext) async throws
    func readNotification(_ id: String, in context: ReaderContext) async throws
    /// These two take 100 at most and change all or none. A server before 0.4.1 does not have them.
    func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws
    func readNotifications(_ ids: [String], in context: ReaderContext) async throws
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

    public func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {
        try await client(of: context).dismissNotifications(ids)
    }

    public func readNotifications(_ ids: [String], in context: ReaderContext) async throws {
        try await client(of: context).readNotifications(ids)
    }
}

extension TimelineSync {
    /// As for timelines, read through the first overlapping page and replace the whole range it covers.
    @concurrent public func refreshNotifications(in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            try await store.journal.asking { asked in
                let before = try await store.notificationIDs(in: context)
                let positions = Dictionary(uniqueKeysWithValues: before.enumerated().map { ($1, $0) })
                var metAt: Int?
                var items = [ServerNotification]()
                var cursor: String?
                var seen = Set<String>()
                for _ in 0..<Self.maxPagesToMeet {
                    let page = try await source.notifications(in: context, cursor: cursor)
                    items += page.items.filter { seen.insert($0.id).inserted }
                    metAt = page.items.compactMap { positions[$0.id] }.max()
                    cursor = page.nextCursor
                    if before.isEmpty || metAt != nil || cursor == nil { break }
                }
                let marker = try await source.notificationMarker(in: context)
                try await store.refreshNotifications(
                    NotificationPage(items: items, nextCursor: cursor), before: before, metAt: metAt, marker: marker,
                    asked: asked, in: context)
            }
        }
    }

    @concurrent public func loadOlderNotifications(in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.run { [store] in
            try await store.journal.asking { asked in
                guard let cursor = try await store.notificationCursor(in: context) else { return }
                let page = try await source.notifications(in: context, cursor: cursor)
                try await store.writeOlderNotifications(page, than: cursor, asked: asked, in: context)
            }
        }
    }

    /// Reads how many are unread. What an event says meanwhile is newer.
    private func readMarker(from source: any NotificationSource, in context: ReaderContext) async throws {
        try await store.journal.asking { asked in
            let marker = try await source.notificationMarker(in: context)
            try await store.markNotifications(marker, asked: asked, in: context)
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
            try await store.journal.asking { asked in
                let marker = try await source.updateNotificationMarker(through: id, in: context)
                try await store.markNotifications(marker, asked: asked, in: context)
            }
        }
    }

    @concurrent public func dismissNotifications(_ ids: [String], in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        let failures = await Self.change(ids) {
            try await source.dismissNotifications($0, in: context)
        } single: {
            try await source.dismissNotification($0, in: context)
        }
        let gone = ids.filter { failures[$0] == nil }
        if !gone.isEmpty {
            try await updates.write { [store] in try await store.removeNotifications(gone, in: context) }
            try? await updates.run { try await self.readMarker(from: source, in: context) }
        }
        if let failure = failures.values.first { throw failure }
    }

    /// Reading notifications never moves the shared marker. The server knows about unread pages and other clients.
    @concurrent public func readNotifications(_ ids: [String], in context: ReaderContext) async throws -> Set<String> {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return [] }
        try await store.setNotifications(ids, read: true, in: context)
        let failures = await Self.change(ids) {
            try await source.readNotifications($0, in: context)
        } single: {
            try await source.readNotification($0, in: context)
        }
        let failed = Set(failures.keys)
        let read = ids.filter { !failed.contains($0) }
        try await updates.write { [store] in
            // A page read meanwhile may have brought back the old state.
            try await store.setNotifications(read, read: true, in: context)
            try await store.setNotifications(Array(failed), read: false, in: context)
        }
        if !read.isEmpty { try? await updates.run { try await self.readMarker(from: source, in: context) } }
        return failed
    }

    /// The failures of a change of `ids`. The server changes all or none: when it does not know one of them any more,
    /// or as a server before 0.4.1 no request for several, each is sent on its own.
    private static func change(
        _ ids: [String], together: ([String]) async throws -> Void,
        single: @escaping @Sendable (String) async throws -> Void
    ) async -> [String: any Error] {
        var failures: [String: any Error] = [:]
        for start in stride(from: 0, to: ids.count, by: 100) {
            let batch = Array(ids[start..<min(start + 100, ids.count)])
            do {
                guard batch.count > 1 else { throw TimelineLoadError.notFound }
                try await together(batch)
            } catch TimelineLoadError.notFound, TimelineLoadError.invalidAnswer, TimelineLoadError.problem(_, 405) {
                failures.merge(await send(batch, single)) { $1 }
            } catch {
                for id in batch { failures[id] = error }
            }
        }
        return failures
    }

    /// One request per notification. A few run side by side.
    private static func send(
        _ ids: [String], _ request: @escaping @Sendable (String) async throws -> Void
    ) async -> [String: any Error] {
        await withTaskGroup(of: (String, (any Error)?).self) { group in
            var waiting = ids.makeIterator()
            func next() {
                guard let id = waiting.next() else { return }
                group.addTask {
                    do {
                        try await request(id)
                        return (id, nil)
                    } catch TimelineLoadError.notFound {
                        // One that is gone needs no change any more.
                        return (id, nil)
                    } catch { return (id, error) }
                }
            }
            for _ in 0..<4 { next() }
            var failures: [String: any Error] = [:]
            for await (id, failure) in group {
                failures[id] = failure
                next()
            }
            return failures
        }
    }

    /// Stores the notification of an event. The number of unread ones is read once for a burst of them, and neither the
    /// stream nor the list waits for it.
    func receive(_ item: ServerNotification, in context: ReaderContext) async throws {
        guard context.isSignedIn, let source = source as? any NotificationSource else { return }
        try await updates.write { [store] in try await store.receive(item, in: context) }
        await updates.soon("marker:" + context.key) { try await self.readMarker(from: source, in: context) }
    }

    /// A server that refuses notification access must not stop the Home stream, nor keep what the stream brings from the
    /// list. A temporary failure is tried again. The tab reports its own refresh errors.
    func catchUpNotifications(in context: ReaderContext) async throws {
        try await store.journal.asking { asked in
            do {
                return try await refreshNotifications(in: context)
            } catch TimelineLoadError.notFound, TimelineLoadError.invalidAnswer {
            } catch TimelineLoadError.problem(_, let status) where status < 500 {
            }
            try await updates.write { [store] in try await store.releaseNotifications(asked: asked, in: context) }
        }
    }
}

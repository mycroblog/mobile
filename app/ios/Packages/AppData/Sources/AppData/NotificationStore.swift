import API
import Domain
import Foundation
import GRDB

extension TimelineStore {
    public func notifications(in context: ReaderContext) async throws -> NotificationSnapshot {
        try await writer.read { db in try Self.notifications(db, in: context) }
    }

    public func observeNotifications(in context: ReaderContext) -> AsyncThrowingStream<NotificationSnapshot, any Error>
    {
        let decoded = DecodedRecords()
        return observe(in: context) { db in try Self.notifications(db, in: context, reusing: decoded) }
    }

    private static func notifications(
        _ db: Database, in context: ReaderContext, reusing decoded: DecodedRecords? = nil
    ) throws -> NotificationSnapshot {
        let rows = try Row.fetchAll(
            db, sql: "SELECT * FROM notification WHERE context = ? ORDER BY position",
            arguments: [context.key])
        let state = try Row.fetchOne(
            db, sql: "SELECT * FROM notificationState WHERE context = ?", arguments: [context.key])
        let (posts, accounts) = try records(
            db, ids: rows.compactMap { $0["postID"] as String? },
            extraAccounts: rows.compactMap { $0["accountID"] as String? }, context: context, reusing: decoded)
        let decoder = JSONDecoder()
        let exclusions = try Exclusions(db, in: context)
        let items = try rows.compactMap { row -> NotificationItem? in
            let data: Data? = row["details"]
            let actor: String? = row["accountID"]
            let post: String? = row["postID"]
            let account = actor.flatMap { accounts[$0] }
            if let account, exclusions.hidesNotification(from: account) { return nil }
            return NotificationItem(
                id: row["id"], kind: row["kind"], createdAt: Date(timeIntervalSince1970: row["createdAt"]),
                isRead: row["isRead"], account: account,
                status: post.flatMap { TimelineItem(id: $0, posts: posts, accounts: accounts) }.map(exclusions.applied),
                eventID: row["eventID"], voiceRoomID: row["voiceRoomID"],
                details: try data.map { try decoder.decode(NotificationDetails.self, from: $0) } ?? .init())
        }
        return NotificationSnapshot(
            items: items,
            unreadCount: state.flatMap { $0["unreadCount"] as Int? } ?? 0,
            hasOlder: state.flatMap { $0["olderCursor"] as String? } != nil,
            wasLoaded: state.flatMap { $0["wasLoaded"] as Bool? } ?? false)
    }

    func notificationIDs(in context: ReaderContext) async throws -> [String] {
        try await writer.read { db in try Self.notificationIDs(db, in: context) }
    }

    private static func notificationIDs(_ db: Database, in context: ReaderContext) throws -> [String] {
        try String.fetchAll(
            db, sql: "SELECT id FROM notification WHERE context = ? ORDER BY position", arguments: [context.key])
    }

    /// Those of `ids` that the server leaves out of a page because of a block or a mute.
    private static func hiddenNotifications(_ db: Database, among ids: Set<String>, in context: ReaderContext) throws
        -> Set<String>
    {
        let exclusions = try Exclusions(db, in: context)
        guard !exclusions.isEmpty else { return [] }
        let rows = try Row.fetchAll(
            db, sql: "SELECT * FROM notification WHERE context = ? AND accountID IS NOT NULL", arguments: [context.key]
        ).filter { ids.contains($0["id"]) }
        let (_, accounts) = try records(db, ids: [], extraAccounts: rows.map { $0["accountID"] }, context: context)
        let hidden = rows.filter { accounts[$0["accountID"]].map(exclusions.hidesNotification(from:)) ?? false }
        return Set(hidden.map { $0["id"] })
    }

    func notificationCursor(in context: ReaderContext) async throws -> String? {
        try await writer.read { db in
            try String.fetchOne(
                db, sql: "SELECT olderCursor FROM notificationState WHERE context = ?", arguments: [context.key])
        }
    }

    static let notificationList = "notifications"

    /// Writes the notification of an event. One that is known stays where it is, with what is known of it.
    func receive(_ item: ServerNotification, in context: ReaderContext) async throws {
        let (posts, accounts) = try Self.records(of: [item])
        let row = try Self.columns(of: item)
        try await writer.write { [self] db in
            guard try !Self.notificationIDs(db, in: context).contains(item.id) else { return }
            try replace(db, posts: posts, accounts: accounts, in: context)
            if journal.holds(item.id, notification: item, for: Self.notificationList, in: context) { return }
            let first = try Int.fetchOne(
                db, sql: "SELECT MIN(position) FROM notification WHERE context = ?", arguments: [context.key])
            try Self.insert(db, row, at: (first ?? 0) - 1, in: context)
            journal.wrote(.entry(Self.notificationList, item.id), in: context)
        }
    }

    /// Puts what came since `asked` into the list, which the server did not let the reader read again.
    func releaseNotifications(asked: Int, in context: ReaderContext) async throws {
        for held in journal.release(Self.notificationList, asked: asked, in: context).reversed() {
            guard let item = held.notification, remaining([item], since: asked, in: context).count == 1 else {
                continue
            }
            try await receive(item, in: context)
        }
    }

    /// Writes the page older than `cursor`, unless the list was replaced since `asked`.
    func writeOlderNotifications(
        _ page: NotificationPage, than cursor: String, asked: Int, in context: ReaderContext
    ) async throws {
        let (posts, accounts) = try Self.records(of: page.items)
        try await writer.write { [self] db in
            let state = try String.fetchOne(
                db, sql: "SELECT olderCursor FROM notificationState WHERE context = ?", arguments: [context.key])
            guard state == cursor else { return }
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            var seen = Set(try Self.notificationIDs(db, in: context))
            let last = try Int.fetchOne(
                db, sql: "SELECT MAX(position) FROM notification WHERE context = ?", arguments: [context.key])
            var position = last ?? 0
            for item in remaining(page.items, since: asked, in: context) where seen.insert(item.id).inserted {
                position += 1
                try Self.insert(db, try Self.columns(of: item), at: position, in: context)
            }
            try Self.setNotificationCursor(db, page.nextCursor, in: context)
        }
    }

    /// Writes the answer to a refresh that began at `asked`. Its `page` met the list as it was `before` at `metAt`.
    /// Preserve the server's order even for opaque IDs. What arrived since stays above, what was read stays read, and
    /// what a block or a mute hides stays in its place.
    func refreshNotifications(
        _ page: NotificationPage, before: [String], metAt: Int?, marker: NotificationMarker, asked: Int,
        in context: ReaderContext
    ) async throws {
        let (posts, accounts) = try Self.records(of: page.items)
        let list = Self.notificationList
        try await writer.write { [self] db in
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            guard !journal.isNewer(.order(list), than: asked, in: context) else { return }
            journal.answered(.order(list), asked: asked, in: context)
            let current = try Row.fetchAll(
                db, sql: "SELECT * FROM notification WHERE context = ? ORDER BY position", arguments: [context.key])
            let order: [String] = current.map { $0["id"] }
            var rows = Dictionary(
                current.map { ($0["id"] as String, Self.columns(of: $0)) }, uniquingKeysWith: { first, _ in first })
            let items = remaining(page.items, since: asked, in: context)
            for item in items
            where rows[item.id] == nil || !journal.isChanged(.notification(item.id), since: asked, in: context) {
                rows[item.id] = try Self.columns(of: item)
            }
            let answered = items.map(\.id)
            let listed = Set(answered)
            let arrivals = Set(journal.arrivals(in: list, since: asked, in: context))
            let held = remaining(
                journal.release(list, asked: asked, in: context).compactMap(\.notification), since: asked, in: context
            ).filter { !listed.contains($0.id) }
            for item in held { rows[item.id] = try Self.columns(of: item) }
            let arrived = held.map(\.id) + order.filter { arrivals.contains($0) && !listed.contains($0) }
            let meets = page.nextCursor != nil && metAt != nil
            let covered = Set(meets ? before[...(metAt ?? 0)] : before[...])
            let older =
                meets ? order.filter { !covered.contains($0) && !arrivals.contains($0) && !listed.contains($0) } : []
            let hidden = try Self.hiddenNotifications(db, among: covered.subtracting(arrived), in: context)
            let entries =
                arrived + Self.keeping(hidden, of: order.filter { covered.contains($0) }, in: answered) + older
            try db.execute(sql: "DELETE FROM notification WHERE context = ?", arguments: [context.key])
            for (position, id) in entries.enumerated() {
                guard let row = rows[id] else { continue }
                try Self.insert(db, row, at: position, in: context)
            }
            if older.isEmpty { try Self.setNotificationCursor(db, page.nextCursor, in: context) }
            // The marker may not know of what arrived since. It is read again for that.
            if arrived.isEmpty { try mark(db, marker, asked: asked, in: context) }
        }
    }

    /// Those of `items` that were neither dismissed nor lost their post since `asked`.
    private func remaining(_ items: [ServerNotification], since asked: Int, in context: ReaderContext)
        -> [ServerNotification]
    {
        items.filter { item in
            !journal.isRemoved(.notification(item.id), since: asked, in: context)
                && item.status.map { remaining($0, since: asked, in: context) == $0.entryIDs } ?? true
        }
    }

    private static func records(of items: [ServerNotification]) throws
        -> (posts: [(Post, Data)], accounts: [(Account, Data)])
    {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (
            try items.flatMap { $0.status?.posts ?? [] }.map { ($0, try encoder.encode($0)) },
            try (items.flatMap { $0.status?.accounts ?? [] } + items.compactMap(\.account))
                .map { ($0, try encoder.encode($0)) }
        )
    }

    /// The columns of a row of `notification` besides where it is.
    private static func columns(of item: ServerNotification) throws -> [String: DatabaseValue] {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let values: [String: (any DatabaseValueConvertible)?] = [
            "id": item.id, "kind": item.kind, "createdAt": item.createdAt.timeIntervalSince1970,
            "isRead": item.isRead, "accountID": item.account?.id, "postID": item.status?.entryIDs.first,
            "eventID": item.eventID, "voiceRoomID": item.voiceRoomID, "details": try encoder.encode(item.details),
        ]
        return values.mapValues { $0?.databaseValue ?? .null }
    }

    private static func columns(of row: Row) -> [String: DatabaseValue] {
        Dictionary(zip(row.columnNames, row.databaseValues), uniquingKeysWith: { first, _ in first })
    }

    private static func insert(
        _ db: Database, _ row: [String: DatabaseValue], at position: Int, in context: ReaderContext
    ) throws {
        let columns = [
            "id", "kind", "createdAt", "isRead", "accountID", "postID", "eventID", "voiceRoomID", "details",
        ]
        try db.execute(
            sql: """
                INSERT INTO notification (context, position, \(columns.joined(separator: ", ")))
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, arguments: [context.key, position] + StatementArguments(columns.map { row[$0] ?? .null }))
    }

    private static func setNotificationCursor(_ db: Database, _ cursor: String?, in context: ReaderContext) throws {
        try db.execute(
            sql: """
                INSERT INTO notificationState (context, olderCursor, wasLoaded) VALUES (?, ?, 1)
                ON CONFLICT(context) DO UPDATE SET olderCursor = excluded.olderCursor, wasLoaded = 1
                """, arguments: [context.key, cursor])
    }

    func removeNotifications(_ ids: [String], in context: ReaderContext) async throws {
        try await writer.write { [self] db in
            for id in ids {
                try db.execute(
                    sql: "DELETE FROM notification WHERE context = ? AND id = ?", arguments: [context.key, id])
                journal.removed(.notification(id), in: context)
            }
        }
    }

    func setNotifications(_ ids: [String], read: Bool, in context: ReaderContext) async throws {
        guard !ids.isEmpty else { return }
        try await writer.write { [self] db in
            for id in ids {
                try db.execute(
                    sql: "UPDATE notification SET isRead = ? WHERE context = ? AND id = ?",
                    arguments: [read, context.key, id])
                journal.wrote(.notification(id), in: context)
            }
        }
    }

    /// Writes the marker of an event, or with `asked` that of the answer to a request made then.
    func markNotifications(_ marker: NotificationMarker, asked: Int? = nil, in context: ReaderContext) async throws {
        try await writer.write { [self] db in try mark(db, marker, asked: asked, in: context) }
    }

    private func mark(_ db: Database, _ marker: NotificationMarker, asked: Int?, in context: ReaderContext) throws {
        if let asked {
            guard !journal.isNewer(.marker, than: asked, in: context) else { return }
            journal.answered(.marker, asked: asked, in: context)
        } else {
            journal.wrote(.marker, in: context)
        }
        try db.execute(
            sql: """
                INSERT INTO notificationState (context, unreadCount) VALUES (?, ?)
                ON CONFLICT(context) DO UPDATE SET unreadCount = excluded.unreadCount
                """, arguments: [context.key, marker.unreadCount])
        let beyond = try String.fetchAll(
            db,
            sql: """
                SELECT id FROM notification WHERE context = ? AND isRead = 0 AND (
                    ? = 0 OR position >= (SELECT position FROM notification WHERE context = ? AND id = ?))
                """, arguments: [context.key, marker.unreadCount, context.key, marker.lastReadID])
        for id in beyond + (marker.ids ?? []) + [marker.id].compactMap(\.self) {
            try db.execute(
                sql: "UPDATE notification SET isRead = 1 WHERE context = ? AND id = ?", arguments: [context.key, id])
            journal.wrote(.notification(id), in: context)
        }
    }
}

extension [String] {
    /// The elements up to `last` and with it, or none without it.
    fileprivate func prefix(through last: String?) -> ArraySlice<String> {
        firstIndex { $0 == last }.map { self[...$0] } ?? []
    }
}

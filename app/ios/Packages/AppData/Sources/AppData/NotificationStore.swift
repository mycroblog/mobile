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
        AsyncThrowingStream { continuation in
            let task = Task {
                let observation = ValueObservation.tracking { db in
                    try Self.notifications(db, in: context)
                }.removeDuplicates()
                do {
                    for try await value in observation.values(in: self.writer) { continuation.yield(value) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    private static func notifications(_ db: Database, in context: ReaderContext) throws -> NotificationSnapshot {
        let rows = try Row.fetchAll(
            db, sql: "SELECT * FROM notification WHERE context = ? ORDER BY position",
            arguments: [context.key])
        let state = try Row.fetchOne(
            db, sql: "SELECT * FROM notificationState WHERE context = ?", arguments: [context.key])
        let (posts, accounts) = try records(
            db, ids: rows.compactMap { $0["postID"] as String? },
            extraAccounts: rows.compactMap { $0["accountID"] as String? }, context: context)
        let decoder = JSONDecoder()
        let items = try rows.map { row in
            let data: Data? = row["details"]
            let actor: String? = row["accountID"]
            let post: String? = row["postID"]
            return NotificationItem(
                id: row["id"], kind: row["kind"], createdAt: Date(timeIntervalSince1970: row["createdAt"]),
                isRead: row["isRead"], account: actor.flatMap { accounts[$0] },
                status: post.flatMap { TimelineItem(id: $0, posts: posts, accounts: accounts) },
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
        try await writer.read { db in
            try String.fetchAll(
                db, sql: "SELECT id FROM notification WHERE context = ? ORDER BY position", arguments: [context.key])
        }
    }

    func notificationCursor(in context: ReaderContext) async throws -> String? {
        try await writer.read { db in
            try String.fetchOne(
                db, sql: "SELECT olderCursor FROM notificationState WHERE context = ?", arguments: [context.key])
        }
    }

    enum NotificationPlacement: Sendable {
        case refresh(through: String?)
        case older
        case live
    }

    /// Preserve the server's order even for opaque IDs. A replayed stream event never moves an item or resets its read flag.
    func writeNotifications(
        _ page: NotificationPage, at placement: NotificationPlacement, marker: NotificationMarker?,
        in context: ReaderContext
    ) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let posts = try page.items.flatMap { $0.status?.posts ?? [] }.map { ($0, try encoder.encode($0)) }
        let accounts = try (page.items.flatMap { $0.status?.accounts ?? [] } + page.items.compactMap(\.account))
            .map { ($0, try encoder.encode($0)) }
        try await writer.write { db in
            var append = false
            var changeCursor = true
            switch placement {
            case .refresh(let last):
                if let last, page.nextCursor != nil {
                    try db.execute(
                        sql: """
                            DELETE FROM notification WHERE context = ? AND position <= (
                                SELECT position FROM notification WHERE context = ? AND id = ?)
                            """, arguments: [context.key, context.key, last])
                    changeCursor =
                        try String.fetchOne(
                            db, sql: "SELECT id FROM notification WHERE context = ? LIMIT 1",
                            arguments: [context.key]) == nil
                } else {
                    try db.execute(sql: "DELETE FROM notification WHERE context = ?", arguments: [context.key])
                }
            case .older: append = true
            case .live:
                changeCursor = false
                if let id = page.items.first?.id,
                    try String.fetchOne(
                        db,
                        sql: "SELECT id FROM notification WHERE context = ? AND id = ?", arguments: [context.key, id])
                        != nil
                {
                    if let marker { try Self.mark(db, marker, in: context) }
                    return
                }
            }
            try Self.replace(db, posts: posts, accounts: accounts, in: context)
            let edge = append ? "MAX" : "MIN"
            let position =
                try Int.fetchOne(
                    db, sql: "SELECT \(edge)(position) FROM notification WHERE context = ?",
                    arguments: [context.key]) ?? 0
            let first = position + (append ? 1 : -page.items.count)
            for (offset, item) in page.items.enumerated() {
                try db.execute(
                    sql: """
                        INSERT OR IGNORE INTO notification (context, id, position, kind, createdAt, isRead, accountID, postID, eventID, voiceRoomID, details)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                    arguments: [
                        context.key, item.id, first + offset, item.kind, item.createdAt.timeIntervalSince1970,
                        item.isRead, item.account?.id, item.status?.entryIDs.first, item.eventID, item.voiceRoomID,
                        try encoder.encode(item.details),
                    ])
            }
            if changeCursor {
                try db.execute(
                    sql: """
                        INSERT INTO notificationState (context, olderCursor, wasLoaded) VALUES (?, ?, 1)
                        ON CONFLICT(context) DO UPDATE SET olderCursor = excluded.olderCursor, wasLoaded = 1
                        """, arguments: [context.key, page.nextCursor])
            }
            if let marker { try Self.mark(db, marker, in: context) }
        }
    }

    func removeNotifications(_ ids: [String], marker: NotificationMarker?, in context: ReaderContext) async throws {
        try await writer.write { db in
            for id in ids {
                try db.execute(
                    sql: "DELETE FROM notification WHERE context = ? AND id = ?", arguments: [context.key, id])
            }
            if let marker { try Self.mark(db, marker, in: context) }
        }
    }

    func setNotifications(_ ids: [String], read: Bool, in context: ReaderContext) async throws {
        guard !ids.isEmpty else { return }
        try await writer.write { db in
            for id in ids {
                try db.execute(
                    sql: "UPDATE notification SET isRead = ? WHERE context = ? AND id = ?",
                    arguments: [read, context.key, id])
            }
        }
    }

    func markNotifications(_ marker: NotificationMarker, in context: ReaderContext) async throws {
        try await writer.write { db in try Self.mark(db, marker, in: context) }
    }

    private static func mark(_ db: Database, _ marker: NotificationMarker, in context: ReaderContext) throws {
        try db.execute(
            sql: """
                INSERT INTO notificationState (context, unreadCount) VALUES (?, ?)
                ON CONFLICT(context) DO UPDATE SET unreadCount = excluded.unreadCount
                """, arguments: [context.key, marker.unreadCount])
        try db.execute(
            sql: """
                UPDATE notification SET isRead = 1
                WHERE context = ? AND isRead = 0 AND (
                    ? = 0 OR position >= (
                        SELECT position FROM notification WHERE context = ? AND id = ?))
                """, arguments: [context.key, marker.unreadCount, context.key, marker.lastReadID])
        for id in (marker.ids ?? []) + [marker.id].compactMap({ $0 }) {
            try db.execute(
                sql: "UPDATE notification SET isRead = 1 WHERE context = ? AND id = ?", arguments: [context.key, id])
        }
    }
}

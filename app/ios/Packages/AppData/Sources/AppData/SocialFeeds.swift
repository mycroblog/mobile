import Domain
import Foundation
import GRDB
import Synchronization

/// References only. Posts, boosts and accounts are resolved from the same rows observed by timelines and threads.
struct StoredSocialFeeds: SocialFeeds {
    let context: ReaderContext
    let sync: TimelineSync
    let client: any SocialService

    func refreshes(for target: SocialRefresh) async -> AsyncStream<Void> {
        await sync.updates.refreshes(for: target, in: context)
    }

    func observe(_ feed: SocialFeed) -> AsyncThrowingStream<SocialPage, any Error> {
        sync.store.observe(in: context) { [context] db in try TimelineStore.socialPage(db, feed: feed, in: context) }
    }

    func observe(post id: String) -> AsyncThrowingStream<TimelineItem?, any Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                let observation = ValueObservation.tracking { db in
                    let (posts, accounts) = try TimelineStore.records(db, ids: [id], context: context)
                    return TimelineItem(id: id, posts: posts, accounts: accounts)
                }.removeDuplicates()
                do {
                    for try await value in observation.values(in: sync.store.writer) { continuation.yield(value) }
                    continuation.finish()
                } catch { continuation.finish(throwing: error) }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    func observeDisplayStates() -> AsyncThrowingStream<[String: PostDisplayState], any Error> {
        sync.store.observeDisplayStates(in: context)
    }

    func saveDisplayState(_ state: PostDisplayState, of postID: String) async throws {
        try await sync.saveDisplayState(state, of: postID, in: context)
    }

    func markRead(_ id: String) async throws -> Conversation {
        let conversation = try await client.conversation(id, markRead: true)
        try await sync.updates.run {
            try await sync.store.updateConversation(id, hidden: false, in: context)
        }
        return conversation
    }

    func hide(_ id: String) async throws {
        try await client.hideConversation(id)
        try await sync.updates.run {
            try await sync.store.updateConversation(id, hidden: true, in: context)
        }
    }

    func account(_ id: String) async -> Account? { try? await sync.store.account(id, in: context) }

    func remove(_ id: String, from feed: SocialFeed) async throws {
        try await sync.updates.run { try await sync.store.removeSocial(id, from: feed, in: context) }
    }

    func load(_ feed: SocialFeed, cursor: String?, pages: Int) async throws -> Int {
        let count = Mutex(1)
        try await sync.updates.run(lane: "social:" + feed.key) {
            let page: SocialPage
            if let cursor {
                page = try await client.page(feed, cursor: cursor)
            } else {
                let newest = try await client.newest(pages, of: feed)
                page = newest.page
                count.withLock { $0 = newest.count }
            }
            try Task.checkCancellation()
            try await sync.store.writeSocial(page, feed: feed, cursor: cursor, in: context)
        }
        return count.withLock { $0 }
    }

    func records<Value: Codable & Equatable & Sendable>(
        _ kind: SocialRecordKind, id: String?, as type: Value.Type
    ) -> AsyncThrowingStream<[SocialRecord<Value>], any Error> {
        sync.store.observe(in: context) { [context] db in
            try TimelineStore.socialRecords(db, kind, id: id, as: type, in: context)
        }
    }

    func save<Value: Codable & Equatable & Sendable>(
        _ records: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool
    ) async throws {
        try await sync.store.saveSocial(records, as: kind, replacing: replacing, in: context)
    }

    func forget(_ kind: SocialRecordKind, id: String) async throws {
        try await sync.store.forgetSocial(kind, id: id, in: context)
    }
}

extension TimelineStore {
    static func socialRecords<Value: Codable & Equatable & Sendable>(
        _ db: Database, _ kind: SocialRecordKind, id: String?, as type: Value.Type, in context: ReaderContext
    ) throws -> [SocialRecord<Value>] {
        var sql = "SELECT id, record FROM socialRecord WHERE context = ? AND kind = ?"
        var arguments: StatementArguments = [context.key, kind.rawValue]
        if let id {
            sql += " AND id = ?"
            arguments += [id]
        }
        let decoder = JSONDecoder()
        // The store is a cache: a record of an earlier version of the app is read from the server again.
        return try Row.fetchAll(db, sql: sql + " ORDER BY position", arguments: arguments).compactMap { row in
            (try? decoder.decode(type, from: row["record"] as Data)).map { SocialRecord(id: row["id"], value: $0) }
        }
    }

    /// Writes `records`, but not over one that was saved after `start`, when these were asked for.
    func saveSocial<Value: Codable & Equatable & Sendable>(
        _ records: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool,
        unlessSavedSince start: Date = .distantFuture, in context: ReaderContext
    ) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        try await writer.write { db in
            let rows = try records.map { record -> (String, Data) in
                // Only a mute and the list of the mutes tell the settings: another answer leaves them as they are.
                guard var value = record.value as? Relationship, value.muting, value.mute == nil else {
                    return (record.id, try encoder.encode(record.value))
                }
                value.mute = try Self.mute(db, of: record.id, in: context)
                return (record.id, try encoder.encode(value))
            }
            if replacing {
                try db.execute(
                    sql: "DELETE FROM socialRecord WHERE context = ? AND kind = ?",
                    arguments: [context.key, kind.rawValue])
            }
            for (position, row) in rows.enumerated() {
                try db.execute(
                    sql: """
                        INSERT INTO socialRecord (context, kind, id, position, record, readAt)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT(context, kind, id) DO UPDATE SET
                            position = excluded.position, record = excluded.record, readAt = excluded.readAt
                        WHERE socialRecord.readAt <= ?
                        """,
                    arguments: [
                        context.key, kind.rawValue, row.0, position, row.1, Date.now.timeIntervalSince1970,
                        start.timeIntervalSince1970,
                    ])
            }
        }
    }

    func forgetSocial(
        _ kind: SocialRecordKind, id: String, unlessSavedSince start: Date = .distantFuture, in context: ReaderContext
    ) async throws {
        try await writer.write { db in
            try db.execute(
                sql: "DELETE FROM socialRecord WHERE context = ? AND kind = ? AND id = ? AND readAt <= ?",
                arguments: [context.key, kind.rawValue, id, start.timeIntervalSince1970])
        }
    }

    func account(_ id: String, in context: ReaderContext) async throws -> Account? {
        try await writer.read { db in
            let record = try Data.fetchOne(
                db, sql: "SELECT record FROM account WHERE context = ? AND id = ?", arguments: [context.key, id])
            return try record.map { try JSONDecoder().decode(Account.self, from: $0) }
        }
    }

    func removeSocial(_ id: String, from feed: SocialFeed, in context: ReaderContext) async throws {
        let key = feed.key
        try await writer.write { db in
            try db.execute(
                sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                arguments: [context.key, key, id])
        }
    }
}

extension TimelineStore {
    func updateConversation(_ id: String, hidden: Bool, in context: ReaderContext) async throws {
        let key = SocialFeed.conversations.key
        try await writer.write { db in
            let statement = hidden ? "DELETE FROM socialEntry" : "UPDATE socialEntry SET unread = 0"
            try db.execute(
                sql: statement + " WHERE context = ? AND feed = ? AND id = ?", arguments: [context.key, key, id])
        }
    }

    static func socialPage(_ db: Database, feed: SocialFeed, in context: ReaderContext) throws -> SocialPage {
        let key = feed.key
        let rows = try Row.fetchAll(
            db, sql: "SELECT * FROM socialEntry WHERE context = ? AND feed = ? ORDER BY position",
            arguments: [context.key, key])
        let cursor = try String.fetchOne(
            db, sql: "SELECT olderCursor FROM socialState WHERE context = ? AND feed = ?",
            arguments: [context.key, key])
        let actors = try rows.map { row -> [String] in
            let text: String = row["actors"]
            return try JSONDecoder().decode([String].self, from: Data(text.utf8))
        }
        let (posts, accounts) = try records(
            db, ids: rows.compactMap { $0["postID"] as String? },
            extraAccounts: actors.flatMap { $0 }, context: context)
        let exclusions = try feed.place.map { ($0, try Exclusions(db, in: context)) }
        let entries = zip(rows, actors).compactMap { row, ids -> SocialEntry? in
            let id: String = row["id"]
            if let count = row["tagCount"] as Int64? { return .tag(name: id, count: count) }
            if let postID = row["postID"] as String? {
                guard let item = TimelineItem(id: postID, posts: posts, accounts: accounts) else { return nil }
                if let unread = row["unread"] as Bool? {
                    return .conversation(
                        Conversation(id: id, accounts: ids.compactMap { accounts[$0] }, latest: item, unread: unread))
                }
                guard let (place, exclusions) = exclusions else { return .post(item) }
                return exclusions.hides(item, at: place) ? nil : .post(exclusions.applied(to: item))
            }
            return accounts[id].map(SocialEntry.account)
        }
        var page = SocialPage(entries: entries, nextCursor: cursor)
        if feed == .mutes {
            for row in rows {
                if let data = row["mute"] as Data? {
                    page.mutes[row["id"] as String] = try JSONDecoder().decode(MuteDetails.self, from: data)
                }
            }
        }
        page.pinnedIDs = Set(rows.compactMap { ($0["pinned"] as Bool) ? ($0["id"] as String) : nil })
        return page
    }

    func writeSocial(
        _ page: SocialPage, feed: SocialFeed, cursor: String?, in context: ReaderContext, live: Bool = false
    ) async throws {
        let key = feed.key
        try await writer.write { db in
            var position = 0
            if live {
                // An event is a single entry, never a page. Keep the pagination cursor and older rows.
                guard let entry = page.entries.first,
                    try Bool.fetchOne(
                        db, sql: "SELECT EXISTS(SELECT 1 FROM socialState WHERE context = ? AND feed = ?)",
                        arguments: [context.key, key]) == true
                else { return }
                let old = try Row.fetchOne(
                    db, sql: "SELECT position, postID FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                    arguments: [context.key, key, entry.id])
                if case .conversation(let message) = entry, let old,
                    old["postID"] as String == message.latest.post.id
                {
                    // Reading on another device must not move the conversation to the top.
                    position = old["position"]
                } else if old != nil, case .post = entry {
                    return
                } else {
                    // Keep zero-based positions for cache pruning, shifting only the rows before this one.
                    let previous: Int = old?["position"] ?? Int.max
                    try db.execute(
                        sql:
                            "UPDATE socialEntry SET position = position + 1 WHERE context = ? AND feed = ? AND position < ?",
                        arguments: [context.key, key, previous])
                }
                if old != nil {
                    try db.execute(
                        sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                        arguments: [context.key, key, entry.id])
                }
            } else if let cursor {
                let stored = try String.fetchOne(
                    db, sql: "SELECT olderCursor FROM socialState WHERE context = ? AND feed = ?",
                    arguments: [context.key, key])
                guard cursor == stored else { return }
                position =
                    try Int.fetchOne(
                        db, sql: "SELECT MAX(position)+1 FROM socialEntry WHERE context = ? AND feed = ?",
                        arguments: [context.key, key]) ?? 0
            } else {
                try db.execute(
                    sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ?", arguments: [context.key, key])
            }
            if !live {
                let next: String? = cursor == page.nextCursor ? nil : page.nextCursor
                try db.execute(
                    sql: """
                        INSERT INTO socialState (context,feed,olderCursor,readAt) VALUES (?,?,?,?)
                        ON CONFLICT(context,feed) DO UPDATE SET olderCursor=excluded.olderCursor, readAt=excluded.readAt
                        """, arguments: [context.key, key, next, Date.now.timeIntervalSince1970])
            }
            var accounts = page.records?.accounts ?? []
            var posts = page.records?.posts ?? []
            let encoder = JSONEncoder()
            for entry in page.entries {
                var postID: String?
                var count: Int64?
                var unread: Bool?
                var actors: [Account] = []
                switch entry {
                case .post(let item):
                    postID = item.id
                    if page.records == nil {
                        posts.append(item.post)
                        accounts.append(item.author)
                    }
                case .account(let account):
                    actors = [account]
                case .tag(_, let total):
                    count = total
                case .conversation(let conversation):
                    postID = conversation.latest.post.id
                    posts.append(conversation.latest.post)
                    accounts.append(conversation.latest.author)
                    actors = conversation.accounts
                    unread = conversation.unread
                }
                accounts += actors
                let ids = String(decoding: try encoder.encode(actors.map(\.id)), as: UTF8.self)
                try db.execute(
                    sql: """
                        INSERT INTO socialEntry (context,feed,position,id,postID,actors,unread,tagCount,pinned,mute)
                        VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT(context,feed,id) DO NOTHING
                        """,
                    arguments: [
                        context.key, key, position, entry.id, postID, ids, unread, count,
                        page.pinnedIDs.contains(entry.id), try page.mutes[entry.id].map { try encoder.encode($0) },
                    ])
                position += db.changesCount
            }
            encoder.outputFormatting = .sortedKeys
            try Self.replace(
                db, posts: try posts.map { ($0, try encoder.encode($0)) },
                accounts: try accounts.map { ($0, try encoder.encode($0)) }, in: context)
        }
    }
}

extension SocialFeed {
    fileprivate var key: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        // Every case holds strings only, which always encode.
        return (try? encoder.encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
}

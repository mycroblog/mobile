import Domain
import Foundation
import GRDB
import Synchronization

/// References only. Posts, boosts and accounts are resolved from the same rows observed by timelines and threads.
struct StoredSocialFeeds: SocialFeeds {
    let context: ReaderContext
    let sync: TimelineSync
    let client: any FeedService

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
        let latest = try await sync.store.latestMessage(of: id, in: context)
        let conversation = try await client.conversation(id, markRead: true)
        try await sync.updates.write {
            try await sync.store.updateConversation(id, hidden: false, latest: latest, in: context)
        }
        return conversation
    }

    func hide(_ id: String) async throws {
        let latest = try await sync.store.latestMessage(of: id, in: context)
        try await client.hideConversation(id)
        try await sync.updates.write {
            try await sync.store.updateConversation(id, hidden: true, latest: latest, in: context)
        }
    }

    func account(_ id: String) async -> Account? { try? await sync.store.account(id, in: context) }

    func remove(_ id: String, from feed: SocialFeed) async throws {
        try await sync.updates.write { try await sync.store.removeSocial(id, from: feed, in: context) }
    }

    func load(_ feed: SocialFeed, cursor: String?, pages: Int) async throws -> Int {
        let count = Mutex(1)
        try await sync.updates.run {
            try await sync.store.journal.asking { asked in
                let page: SocialPage
                if let cursor {
                    page = try await client.page(feed, cursor: cursor)
                } else {
                    let newest = try await client.newest(pages, of: feed)
                    page = newest.page
                    count.withLock { $0 = newest.count }
                }
                try Task.checkCancellation()
                try await sync.store.writeSocial(page, feed: feed, cursor: cursor, asked: asked, in: context)
            }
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
        _ records: [SocialRecord<Value>], as kind: SocialRecordKind, replacing: Bool, unlessSavedSince start: Date
    ) async throws {
        try await sync.store.saveSocial(
            records, as: kind, replacing: replacing, unlessSavedSince: start, in: context)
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
        try await writer.write { [self] db in
            try db.execute(
                sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                arguments: [context.key, key, id])
            journal.removed(.entry(key, id), in: context)
        }
    }
}

extension TimelineStore {
    /// The last message of the stored conversation `id`.
    func latestMessage(of id: String, in context: ReaderContext) async throws -> String? {
        try await writer.read { db in try Self.latestMessage(db, of: id, in: context) }
    }

    private static func latestMessage(_ db: Database, of id: String, in context: ReaderContext) throws -> String? {
        try String.fetchOne(
            db, sql: "SELECT postID FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
            arguments: [context.key, SocialFeed.conversations.key, id])
    }

    /// The answer to a change of the conversation whose last message was `latest`. With a message that came since it is
    /// unread, and in the list again.
    func updateConversation(_ id: String, hidden: Bool, latest: String?, in context: ReaderContext) async throws {
        let key = SocialFeed.conversations.key
        let part = WriteJournal.Part.entry(key, id)
        try await writer.write { [self] db in
            let current = try Self.latestMessage(db, of: id, in: context)
            guard current == nil || current == latest else { return }
            let statement = hidden ? "DELETE FROM socialEntry" : "UPDATE socialEntry SET unread = 0"
            try db.execute(
                sql: statement + " WHERE context = ? AND feed = ? AND id = ?", arguments: [context.key, key, id])
            if hidden { journal.removed(part, in: context) } else { journal.wrote(part, in: context) }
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

    /// Writes an event of `feed`: a single entry, never a page. The cursor and the older entries stay.
    func receive(_ page: SocialPage, in feed: SocialFeed, of context: ReaderContext) async throws {
        let key = feed.key
        let (posts, accounts) = try Self.records(of: page)
        try await writer.write { [self] db in
            guard let entry = page.entries.first,
                try Bool.fetchOne(
                    db, sql: "SELECT EXISTS(SELECT 1 FROM socialState WHERE context = ? AND feed = ?)",
                    arguments: [context.key, key]) == true
            else { return }
            let old = try Row.fetchOne(
                db, sql: "SELECT position, postID FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                arguments: [context.key, key, entry.id])
            var position = 0
            if case .conversation(let message) = entry, let old, old["postID"] as String == message.latest.post.id {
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
            try db.execute(
                sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ? AND id = ?",
                arguments: [context.key, key, entry.id])
            try Self.insert(db, try Self.columns(of: entry, on: page), at: position, of: key, in: context)
            journal.wrote(.entry(key, entry.id), in: context)
            try replace(db, posts: posts, accounts: accounts, in: context)
        }
    }

    /// Writes the page that a request made at `asked` answered: the one after `cursor`, or without one the newest. What
    /// arrived since stays above it, and what a block or a mute hides stays in its place.
    func writeSocial(
        _ page: SocialPage, feed: SocialFeed, cursor: String?, asked: Int, in context: ReaderContext
    ) async throws {
        let key = feed.key
        let (posts, accounts) = try Self.records(of: page)
        try await writer.write { [self] db in
            let state = try String.fetchOne(
                db, sql: "SELECT olderCursor FROM socialState WHERE context = ? AND feed = ?",
                arguments: [context.key, key])
            // The list started again during the request: this page no longer follows its last one.
            if let cursor, cursor != state { return }
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            if cursor == nil {
                guard !journal.isNewer(.order(key), than: asked, in: context) else { return }
                journal.answered(.order(key), asked: asked, in: context)
            }
            let current = try Row.fetchAll(
                db, sql: "SELECT * FROM socialEntry WHERE context = ? AND feed = ? ORDER BY position",
                arguments: [context.key, key])
            var rows = Dictionary(
                current.map { ($0["id"] as String, Self.columns(of: $0)) }, uniquingKeysWith: { first, _ in first })
            let order: [String] = current.map { $0["id"] }
            let arrivals = Set(journal.arrivals(in: key, since: asked, in: context))
            // What came with a newer message moved up.
            var moved = Set<String>()
            var seen = Set<String>()
            var answered: [String] = []
            for entry in page.entries where seen.insert(entry.id).inserted {
                let part = WriteJournal.Part.entry(key, entry.id)
                let post = Self.post(of: entry)
                if journal.isRemoved(part, since: asked, in: context)
                    || post.map({ isRemoved($0.post, id: $0.id, since: asked, in: context) }) == true
                {
                    continue
                }
                let fresh = try Self.columns(of: entry, on: page)
                if let row = rows[entry.id], journal.isChanged(part, since: asked, in: context) {
                    if row["postID"] != fresh["postID"] { moved.insert(entry.id) }
                } else if cursor == nil || rows[entry.id] == nil {
                    rows[entry.id] = fresh
                }
                answered.append(entry.id)
            }
            let entries: [String]
            if cursor != nil {
                let known = Set(order)
                entries = order + answered.filter { !known.contains($0) }
            } else {
                let listed = Set(answered)
                let above = order.filter { moved.contains($0) || (arrivals.contains($0) && !listed.contains($0)) }
                let last = page.nextCursor == nil ? order.count - 1 : order.lastIndex(where: listed.contains) ?? -1
                let hidden = try Self.hiddenIDs(db, of: feed, in: context).subtracting(above)
                entries =
                    above
                    + Self.keeping(hidden, of: order.prefix(last + 1), in: answered.filter { !moved.contains($0) })
            }
            let next: String? = cursor == page.nextCursor ? nil : page.nextCursor
            try db.execute(
                sql: """
                    INSERT INTO socialState (context,feed,olderCursor,readAt) VALUES (?,?,?,?)
                    ON CONFLICT(context,feed) DO UPDATE SET olderCursor=excluded.olderCursor, readAt=excluded.readAt
                    """, arguments: [context.key, key, next, Date.now.timeIntervalSince1970])
            try db.execute(
                sql: "DELETE FROM socialEntry WHERE context = ? AND feed = ?", arguments: [context.key, key])
            for (position, id) in entries.enumerated() {
                guard let row = rows[id] else { continue }
                try Self.insert(db, row, at: position, of: key, in: context)
            }
        }
    }

    /// The entries of `feed` that a block or a mute hides now.
    private static func hiddenIDs(_ db: Database, of feed: SocialFeed, in context: ReaderContext) throws -> Set<String>
    {
        guard let place = feed.place else { return [] }
        let exclusions = try Exclusions(db, in: context)
        guard !exclusions.isEmpty else { return [] }
        let ids = try String.fetchAll(
            db, sql: "SELECT postID FROM socialEntry WHERE context = ? AND feed = ? AND postID IS NOT NULL",
            arguments: [context.key, feed.key])
        let (posts, accounts) = try records(db, ids: ids, context: context)
        let items = ids.compactMap { TimelineItem(id: $0, posts: posts, accounts: accounts) }
        return Set(items.filter { exclusions.hides($0, at: place) }.map(\.id))
    }

    private static func post(of entry: SocialEntry) -> TimelineItem? {
        switch entry {
        case .post(let item): item
        case .conversation(let conversation): conversation.latest
        case .account, .tag: nil
        }
    }

    private static func actors(of entry: SocialEntry) -> [Account] {
        switch entry {
        case .account(let account): [account]
        case .conversation(let conversation): conversation.accounts
        case .post, .tag: []
        }
    }

    private static func records(of page: SocialPage) throws -> (posts: [(Post, Data)], accounts: [(Account, Data)]) {
        var posts = page.records?.posts ?? []
        var accounts = page.records?.accounts ?? []
        for entry in page.entries {
            if let item = post(of: entry) {
                if case .post = entry, page.records != nil { continue }
                posts.append(item.post)
                accounts.append(item.author)
            }
            accounts += actors(of: entry)
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (try posts.map { ($0, try encoder.encode($0)) }, try accounts.map { ($0, try encoder.encode($0)) })
    }

    /// The columns of a row of `socialEntry` besides where it is.
    private static func columns(of entry: SocialEntry, on page: SocialPage) throws -> [String: DatabaseValue] {
        let encoder = JSONEncoder()
        var values: [String: (any DatabaseValueConvertible)?] = [
            "id": entry.id, "pinned": page.pinnedIDs.contains(entry.id),
            "actors": String(decoding: try encoder.encode(actors(of: entry).map(\.id)), as: UTF8.self),
            "mute": try page.mutes[entry.id].map { try encoder.encode($0) },
        ]
        switch entry {
        case .post(let item): values["postID"] = item.id
        case .conversation(let conversation):
            values["postID"] = conversation.latest.post.id
            values["unread"] = conversation.unread
        case .tag(_, let count): values["tagCount"] = count
        case .account: break
        }
        return values.mapValues { $0?.databaseValue ?? .null }
    }

    private static func columns(of row: Row) -> [String: DatabaseValue] {
        Dictionary(zip(row.columnNames, row.databaseValues), uniquingKeysWith: { first, _ in first })
    }

    private static func insert(
        _ db: Database, _ row: [String: DatabaseValue], at position: Int, of key: String, in context: ReaderContext
    ) throws {
        let columns = ["id", "postID", "actors", "unread", "tagCount", "pinned", "mute"]
        try db.execute(
            sql: """
                INSERT INTO socialEntry (context,feed,position,\(columns.joined(separator: ",")))
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,
            arguments: [context.key, key, position] + StatementArguments(columns.map { row[$0] ?? .null }))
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

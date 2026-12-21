import Domain
import Foundation
import GRDB

/// References only. Posts, boosts and accounts are resolved from the same rows observed by timelines and threads.
struct StoredSocialFeeds: SocialFeeds {
    let context: ReaderContext
    let sync: TimelineSync
    let client: any SocialService

    func refreshes(for target: SocialRefresh) async -> AsyncStream<Void> {
        await sync.updates.refreshes(for: target, in: context)
    }

    func observe(_ feed: SocialFeed) -> AsyncThrowingStream<SocialPage, any Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                let observation = ValueObservation.tracking { db in
                    try TimelineStore.socialPage(db, feed: feed, in: context)
                }.removeDuplicates()
                do {
                    for try await value in observation.values(in: sync.store.writer) { continuation.yield(value) }
                    continuation.finish()
                } catch { continuation.finish(throwing: error) }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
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

    func load(_ feed: SocialFeed, cursor: String?) async throws {
        try await sync.updates.run {
            let page = try await client.page(feed, cursor: cursor)
            try Task.checkCancellation()
            try await sync.store.writeSocial(page, feed: feed, cursor: cursor, in: context)
        }
    }
}

extension TimelineStore {
    func updateConversation(_ id: String, hidden: Bool, in context: ReaderContext) async throws {
        let key = try SocialFeed.conversations.key
        try await writer.write { db in
            let statement = hidden ? "DELETE FROM socialEntry" : "UPDATE socialEntry SET unread = 0"
            try db.execute(
                sql: statement + " WHERE context = ? AND feed = ? AND id = ?", arguments: [context.key, key, id])
        }
    }

    static func socialPage(_ db: Database, feed: SocialFeed, in context: ReaderContext) throws -> SocialPage {
        let key = try feed.key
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
        let entries = zip(rows, actors).compactMap { row, ids -> SocialEntry? in
            let id: String = row["id"]
            if let count = row["tagCount"] as Int64? { return .tag(name: id, count: count) }
            if let postID = row["postID"] as String? {
                guard let item = TimelineItem(id: postID, posts: posts, accounts: accounts) else { return nil }
                if let unread = row["unread"] as Bool? {
                    return .conversation(
                        Conversation(id: id, accounts: ids.compactMap { accounts[$0] }, latest: item, unread: unread))
                }
                return .post(item)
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
        let key = try feed.key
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
        get throws {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .sortedKeys
            return String(decoding: try encoder.encode(self), as: UTF8.self)
        }
    }
}

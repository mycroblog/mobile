// The store of ADR-0008: one record per post and per account, keyed by (context, ID), and the timelines as ordered
// lists of post IDs per (context, timeline). The screens read it; only TimelineSync writes it (ADR-0008 §1).
import Domain
import Foundation
import GRDB

/// The SQLite store of the app (ADR-0008 §7), which only the app's own process opens (ADR-0008 §5).
public final class TimelineStore: ReaderStore {
    /// The most entries a timeline keeps after a launch (ADR-0008 §3).
    public static let maxEntriesPerTimeline = 1000
    /// The most threads the store keeps after a launch, the ones read last.
    public static let maxThreads = 50

    let writer: any DatabaseWriter

    private init(writer: any DatabaseWriter) throws {
        self.writer = writer
        try Self.migrator.migrate(writer)
    }

    /// A store in a file at `url`.
    public static func onDisk(at url: URL) throws -> TimelineStore {
        try FileManager.default.createDirectory(
            at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        return try TimelineStore(writer: DatabasePool(path: url.path(percentEncoded: false)))
    }

    /// A store in memory, which goes away with it: for tests and previews.
    public static func inMemory() throws -> TimelineStore {
        try TimelineStore(writer: DatabaseQueue())
    }

    /// The app's store, in its Caches directory: everything in it can be read again from the servers (ADR-0008 §1),
    /// so the system may purge it and it is not backed up.
    public static func app() throws -> TimelineStore {
        try cache(in: URL.cachesDirectory.appending(path: "Store"))
    }

    /// The store of `directory`, which holds nothing else. One that cannot be opened is deleted and made again, and
    /// when the device refuses that too, the store is in memory, so that timelines are read all the same.
    public static func cache(in directory: URL) throws -> TimelineStore {
        let file = directory.appending(path: "store.sqlite")
        if let store = try? onDisk(at: file) { return store }
        try? FileManager.default.removeItem(at: directory)
        if let store = try? onDisk(at: file) { return store }
        return try inMemory()
    }

    private static var migrator: DatabaseMigrator {
        var migrator = DatabaseMigrator()
        migrator.registerMigration("v1") { db in
            try db.execute(
                sql: """
                    CREATE TABLE account (
                        context TEXT NOT NULL, id TEXT NOT NULL, record BLOB NOT NULL,
                        PRIMARY KEY (context, id));
                    CREATE TABLE post (
                        context TEXT NOT NULL, id TEXT NOT NULL, accountID TEXT NOT NULL, boostOf TEXT,
                        record BLOB NOT NULL,
                        PRIMARY KEY (context, id));
                    CREATE TABLE timelineEntry (
                        context TEXT NOT NULL, timeline TEXT NOT NULL, position INTEGER NOT NULL, postID TEXT NOT NULL,
                        PRIMARY KEY (context, timeline, position));
                    CREATE TABLE timelineState (
                        context TEXT NOT NULL, timeline TEXT NOT NULL, olderCursor TEXT,
                        reachedEnd INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (context, timeline));
                    CREATE TABLE readingPosition (
                        context TEXT NOT NULL, timeline TEXT NOT NULL, anchorID TEXT NOT NULL, offset REAL NOT NULL,
                        PRIMARY KEY (context, timeline));
                    """)
        }
        migrator.registerMigration("v2: post display") { db in
            try db.execute(
                sql: """
                    CREATE TABLE postDisplay (
                        context TEXT NOT NULL, postID TEXT NOT NULL,
                        isContentOpen INTEGER NOT NULL, isMediaShown INTEGER NOT NULL,
                        PRIMARY KEY (context, postID));
                    """)
        }
        migrator.registerMigration("v3: thread") { db in
            try db.execute(
                sql: """
                    CREATE TABLE thread (
                        context TEXT NOT NULL, focusID TEXT NOT NULL, ancestors TEXT NOT NULL, descendants TEXT NOT NULL,
                        isGone INTEGER NOT NULL, readAt REAL NOT NULL,
                        PRIMARY KEY (context, focusID));
                    """)
        }
        migrator.registerMigration("v4: notifications") { db in
            try db.execute(
                sql: """
                    CREATE TABLE notification (
                        context TEXT NOT NULL, id TEXT NOT NULL, position INTEGER NOT NULL, kind TEXT NOT NULL,
                        createdAt REAL NOT NULL, isRead INTEGER NOT NULL, accountID TEXT, postID TEXT,
                        PRIMARY KEY (context, id));
                    CREATE INDEX notificationOrder ON notification(context, position);
                    CREATE TABLE notificationState (
                        context TEXT PRIMARY KEY, olderCursor TEXT, unreadCount INTEGER NOT NULL DEFAULT 0,
                        wasLoaded INTEGER NOT NULL DEFAULT 0);
                    """)
        }
        migrator.registerMigration("v5: social feeds") { db in
            try db.execute(
                sql: """
                    CREATE TABLE socialState (
                        context TEXT NOT NULL, feed TEXT NOT NULL, olderCursor TEXT, readAt REAL NOT NULL,
                        PRIMARY KEY(context, feed));
                    CREATE TABLE socialEntry (
                        context TEXT NOT NULL, feed TEXT NOT NULL, position INTEGER NOT NULL, id TEXT NOT NULL,
                        postID TEXT, actors TEXT NOT NULL, unread INTEGER, tagCount INTEGER,
                        PRIMARY KEY(context, feed, id),
                        FOREIGN KEY(context, feed) REFERENCES socialState(context, feed) ON DELETE CASCADE);
                    CREATE INDEX socialPost ON socialEntry(context, postID);
                    """)
        }
        migrator.registerMigration("v6: notification destinations") { db in
            try db.execute(sql: "ALTER TABLE notification ADD COLUMN eventID TEXT")
            try db.execute(sql: "ALTER TABLE notification ADD COLUMN voiceRoomID TEXT")
        }
        migrator.registerMigration("v7: notification actions") { db in
            try db.execute(sql: "ALTER TABLE notification ADD COLUMN details BLOB")
        }
        migrator.registerMigration("v8: profile pins") { db in
            try db.execute(sql: "ALTER TABLE socialEntry ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        }
        migrator.registerMigration("v9: mute metadata") { db in
            try db.execute(sql: "ALTER TABLE socialEntry ADD COLUMN mute BLOB")
        }
        migrator.registerMigration("v10: social records") { db in
            try db.execute(
                sql: """
                    CREATE TABLE socialRecord (
                        context TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, position INTEGER NOT NULL,
                        record BLOB NOT NULL, readAt REAL NOT NULL,
                        PRIMARY KEY(context, kind, id));
                    """)
        }
        migrator.registerMigration("v11: timelines cut short") { db in
            try db.execute(sql: "ALTER TABLE timelineState ADD COLUMN isCutShort INTEGER NOT NULL DEFAULT 0")
        }
        return migrator
    }

    // MARK: Reading

    /// The timeline `timeline` of `context` now.
    public func snapshot(of timeline: PublicTimeline, in context: ReaderContext) async throws -> TimelineSnapshot {
        try await writer.read { db in try Self.snapshot(db, timeline: timeline, context: context) }
    }

    /// The timeline `timeline` of `context`, now and after every change.
    public func observe(
        _ timeline: PublicTimeline,
        in context: ReaderContext
    ) -> AsyncThrowingStream<TimelineSnapshot, any Error> {
        let decoded = DecodedRecords()
        return observe(in: context) { db in
            try Self.snapshot(db, timeline: timeline, context: context, reusing: decoded)
        }
    }

    /// The thread around the post `postID` of `context` now.
    public func thread(of postID: String, in context: ReaderContext) async throws -> ThreadSnapshot {
        try await writer.read { db in try Self.thread(db, postID: postID, context: context) }
    }

    /// The thread around the post `postID` of `context`, now and after every change, such as a post of it changed by
    /// a timeline (ADR-0008 §2).
    public func observeThread(
        of postID: String,
        in context: ReaderContext
    ) -> AsyncThrowingStream<ThreadSnapshot, any Error> {
        let decoded = DecodedRecords()
        return publish { db in try Self.thread(db, postID: postID, context: context, reusing: decoded) }
    }

    private static func thread(
        _ db: Database, postID: String, context: ReaderContext, reusing decoded: DecodedRecords? = nil
    ) throws -> ThreadSnapshot {
        let row = try Row.fetchOne(
            db,
            sql: "SELECT ancestors, descendants, isGone FROM thread WHERE context = ? AND focusID = ?",
            arguments: [context.key, postID])
        let decoder = JSONDecoder()
        func ids(_ column: String) throws -> [String] {
            guard let row, let json = row[column] as String? else { return [] }
            return try decoder.decode([String].self, from: Data(json.utf8))
        }
        let ancestorIDs = try ids("ancestors")
        let descendantIDs = try ids("descendants")
        let isGone: Bool = row.flatMap { $0["isGone"] as Bool? } ?? false
        let (posts, accounts) = try records(
            db, ids: ancestorIDs + [postID] + descendantIDs, context: context, reusing: decoded)
        guard !isGone, let focus = posts[postID] else {
            return ThreadSnapshot(items: [], wasLoaded: row != nil, isGone: isGone)
        }
        let entries = ThreadEntry.entries(
            focus: focus,
            ancestors: ancestorIDs.compactMap { posts[$0] },
            descendants: descendantIDs.compactMap { posts[$0] })
        let items = entries.compactMap { entry -> ThreadItem? in
            guard let post = posts[entry.id], let author = accounts[post.accountID] else { return nil }
            return ThreadItem(entry: entry, post: post, author: author)
        }
        return ThreadSnapshot(items: items, wasLoaded: row != nil, isGone: false)
    }

    /// The IDs of the entries of `timeline`, newest first.
    public func entryIDs(of timeline: PublicTimeline, in context: ReaderContext) async throws -> [String] {
        try await writer.read { db in try Self.entryIDs(db, timeline: timeline, context: context) }
    }

    /// Where the reader was in `timeline`, or nil when nothing was saved.
    public func readingPosition(of timeline: PublicTimeline, in context: ReaderContext) async throws -> ReadingPosition?
    {
        try await writer.read { db in
            try Row.fetchOne(
                db,
                sql: "SELECT anchorID, offset FROM readingPosition WHERE context = ? AND timeline = ?",
                arguments: [context.key, timeline.rawValue]
            ).map { ReadingPosition(anchorID: $0["anchorID"], offset: $0["offset"]) }
        }
    }

    static func entryIDs(_ db: Database, timeline: PublicTimeline, context: ReaderContext) throws -> [String] {
        try String.fetchAll(
            db,
            sql: "SELECT postID FROM timelineEntry WHERE context = ? AND timeline = ? ORDER BY position",
            arguments: [context.key, timeline.rawValue])
    }

    static func snapshot(
        _ db: Database, timeline: PublicTimeline, context: ReaderContext, reusing decoded: DecodedRecords? = nil
    ) throws -> TimelineSnapshot {
        let ids = try entryIDs(db, timeline: timeline, context: context)
        let state = try Row.fetchOne(
            db,
            sql: "SELECT olderCursor, reachedEnd, isCutShort FROM timelineState WHERE context = ? AND timeline = ?",
            arguments: [context.key, timeline.rawValue])
        let (posts, accounts) = try records(db, ids: ids, context: context, reusing: decoded)
        let cursor: String? = state.flatMap { $0["olderCursor"] as String? }
        let reachedEnd: Bool = state.flatMap { $0["reachedEnd"] as Bool? } ?? false
        let exclusions = try Exclusions(db, in: context)
        return TimelineSnapshot(
            items: ids.compactMap { TimelineItem(id: $0, posts: posts, accounts: accounts) }
                .filter { !exclusions.hides($0, at: timeline.place) }.map(exclusions.applied),
            hasOlder: cursor != nil && !reachedEnd,
            wasLoaded: state != nil,
            isCutShort: state.flatMap { $0["isCutShort"] as Bool? } ?? false
        )
    }

    /// The posts `ids` with those they boost, and the accounts of all of them. An observation gives what it `decoded`
    /// before.
    static func records(
        _ db: Database, ids: [String], extraAccounts: [String] = [], context: ReaderContext,
        reusing decoded: DecodedRecords? = nil
    ) throws -> ([String: Post], [String: Account]) {
        let decoder = JSONDecoder()
        var posts: [String: Post] = [:]
        for post in try fetchPosts(db, ids: ids, context: context, decoder: decoder, reusing: decoded) {
            posts[post.id] = post
        }
        let boosted = posts.values.compactMap(\.boostOf).filter { posts[$0] == nil }
        for post in try fetchPosts(db, ids: boosted, context: context, decoder: decoder, reusing: decoded) {
            posts[post.id] = post
        }
        let accountIDs = Set(posts.values.map(\.accountID)).union(extraAccounts)
        var accounts: [String: Account] = [:]
        for account in try fetchAccounts(
            db, ids: Array(accountIDs), context: context, decoder: decoder, reusing: decoded)
        {
            accounts[account.id] = account
        }
        decoded?.keep(posts: Set(posts.keys), accounts: Set(accounts.keys))
        return (posts, accounts)
    }

    private static func fetchPosts(
        _ db: Database, ids: [String], context: ReaderContext, decoder: JSONDecoder, reusing decoded: DecodedRecords?
    ) throws -> [Post] {
        guard !ids.isEmpty else { return [] }
        let rows = try Row.fetchAll(
            db,
            sql: "SELECT id, record FROM post WHERE context = ? AND id IN (\(placeholders(ids.count)))",
            arguments: StatementArguments([context.key] + ids))
        return try rows.map { row in
            let data: Data = row["record"]
            return try decoded?.post(row["id"], from: data, with: decoder) ?? decoder.decode(Post.self, from: data)
        }
    }

    private static func fetchAccounts(
        _ db: Database, ids: [String], context: ReaderContext, decoder: JSONDecoder, reusing decoded: DecodedRecords?
    ) throws -> [Account] {
        guard !ids.isEmpty else { return [] }
        let rows = try Row.fetchAll(
            db,
            sql: "SELECT id, record FROM account WHERE context = ? AND id IN (\(placeholders(ids.count)))",
            arguments: StatementArguments([context.key] + ids))
        return try rows.map { row in
            let data: Data = row["record"]
            return try decoded?.account(row["id"], from: data, with: decoder)
                ?? decoder.decode(Account.self, from: data)
        }
    }

    private static func placeholders(_ count: Int) -> String {
        Array(repeating: "?", count: count).joined(separator: ",")
    }

    /// What the reader opened or showed of the posts of `context`, by post ID, now and after every change, so that
    /// every screen of a post shows the one kept choice.
    public func observeDisplayStates(in context: ReaderContext) -> AsyncThrowingStream<
        [String: PostDisplayState], any Error
    > {
        publish { db in try Self.displayStates(db, context: context) }
    }

    /// What the reader opened or showed of the posts of `context`, by post ID; a post that is missing has its content
    /// warning closed and its hidden media hidden.
    public func displayStates(in context: ReaderContext) async throws -> [String: PostDisplayState] {
        try await writer.read { db in try Self.displayStates(db, context: context) }
    }

    private static func displayStates(_ db: Database, context: ReaderContext) throws -> [String: PostDisplayState] {
        var states: [String: PostDisplayState] = [:]
        for row in try Row.fetchAll(
            db,
            sql: "SELECT postID, isContentOpen, isMediaShown FROM postDisplay WHERE context = ?",
            arguments: [context.key])
        {
            let postID: String = row["postID"]
            states[postID] = PostDisplayState(isContentOpen: row["isContentOpen"], isMediaShown: row["isMediaShown"])
        }
        return states
    }

    // MARK: Writing (TimelineSync only)

    func saveDisplayState(_ state: PostDisplayState, of postID: String, in context: ReaderContext) async throws {
        try await writer.write { db in
            if state == PostDisplayState() {
                try db.execute(
                    sql: "DELETE FROM postDisplay WHERE context = ? AND postID = ?", arguments: [context.key, postID])
            } else {
                try db.execute(
                    sql: """
                        INSERT OR REPLACE INTO postDisplay (context, postID, isContentOpen, isMediaShown)
                        VALUES (?, ?, ?, ?)
                        """,
                    arguments: [context.key, postID, state.isContentOpen, state.isMediaShown])
            }
        }
    }

    /// The state of paging of `timeline`: the cursor of the page older than its last entry, and whether the server
    /// has none.
    struct PagingState: Sendable, Equatable {
        var olderCursor: String?
        var reachedEnd: Bool
        /// Whether the end is where the store let older entries go, not the end of the server's list.
        var isCutShort = false
    }

    func pagingState(of timeline: PublicTimeline, in context: ReaderContext) async throws -> PagingState? {
        try await writer.read { db in
            try Row.fetchOne(
                db,
                sql: "SELECT olderCursor, reachedEnd, isCutShort FROM timelineState WHERE context = ? AND timeline = ?",
                arguments: [context.key, timeline.rawValue]
            ).map {
                PagingState(
                    olderCursor: $0["olderCursor"], reachedEnd: $0["reachedEnd"], isCutShort: $0["isCutShort"])
            }
        }
    }

    static func replace(
        _ db: Database, posts: [(Post, Data)], accounts: [(Account, Data)], in context: ReaderContext
    ) throws {
        for (post, record) in posts {
            try db.execute(
                sql: "INSERT OR REPLACE INTO post (context, id, accountID, boostOf, record) VALUES (?, ?, ?, ?, ?)",
                arguments: [context.key, post.id, post.accountID, post.boostOf, record])
        }
        for (account, record) in accounts {
            try db.execute(
                sql: "INSERT OR REPLACE INTO account (context, id, record) VALUES (?, ?, ?)",
                arguments: [context.key, account.id, record])
        }
    }

    /// A live edit replaces the canonical records only. A new entry goes before the first position, leaving
    /// older cursors and the order of already known entries intact, even when a catch-up page included it.
    func receive(_ page: PostPage, addingTo timeline: PublicTimeline?, in context: ReaderContext) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let posts = try page.posts.map { ($0, try encoder.encode($0)) }
        let accounts = try page.accounts.map { ($0, try encoder.encode($0)) }
        try await writer.write { db in
            if timeline == nil {
                guard let id = page.entryIDs.first,
                    try String.fetchOne(
                        db, sql: "SELECT id FROM post WHERE context = ? AND id = ?",
                        arguments: [context.key, id]) != nil
                else { return }
            }
            try Self.replace(db, posts: posts, accounts: accounts, in: context)
            guard let timeline else { return }
            for id in page.entryIDs.reversed() {
                try db.execute(
                    sql: """
                        INSERT INTO timelineEntry (context, timeline, position, postID)
                        SELECT ?, ?, COALESCE(MIN(position), 1) - 1, ? FROM timelineEntry
                        WHERE context = ? AND timeline = ?
                        HAVING COUNT(CASE WHEN postID = ? THEN 1 END) = 0
                        """,
                    arguments: [context.key, timeline.rawValue, id, context.key, timeline.rawValue, id])
            }
        }
    }

    /// The embedded preview belongs to its quoting post and may be the only copy of a deleted source.
    private static func clearQuotes(_ db: Database, source: String?, in context: ReaderContext) throws {
        let decoder = JSONDecoder()
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let records = try Data.fetchAll(
            db, sql: "SELECT record FROM post WHERE context = ? AND instr(CAST(record AS TEXT), ?) > 0",
            arguments: [context.key, "\"quote\":"])
        for record in records {
            var post = try decoder.decode(Post.self, from: record)
            guard let id = post.quote?.postID, source == nil || source == id else { continue }
            let state = source == nil ? "pending" : "deleted"
            post.quote = PostQuote(state: state)
            post.actions?.quoteState = state
            post.actions?.quotedPostID = nil
            try db.execute(
                sql: "UPDATE post SET record = ? WHERE context = ? AND id = ?",
                arguments: [try encoder.encode(post), context.key, post.id])
        }
    }

    /// Only the server knows which quote previews a new keyword filter matches: none shows until it is read again.
    func expireQuotes(in context: ReaderContext) async throws {
        try await writer.write { db in try Self.clearQuotes(db, source: nil, in: context) }
    }

    /// Drop the post and all its boosts from every list in this account. A thread opened on the deleted
    /// post becomes unavailable. Other threads resolve their IDs against the remaining post records.
    func deletePost(_ id: String, in context: ReaderContext) async throws {
        try await writer.write { db in
            try Self.clearQuotes(db, source: id, in: context)
            let boosts = try String.fetchAll(
                db, sql: "SELECT id FROM post WHERE context = ? AND boostOf = ?", arguments: [context.key, id])
            for removed in [id] + boosts {
                try db.execute(
                    sql: """
                        UPDATE notificationState SET unreadCount = MAX(0, unreadCount - (
                            SELECT COUNT(*) FROM notification WHERE context = ? AND postID = ? AND isRead = 0))
                        WHERE context = ?
                        """, arguments: [context.key, removed, context.key])
                for (table, column) in [
                    ("socialEntry", "postID"), ("notification", "postID"),
                    ("timelineEntry", "postID"), ("postDisplay", "postID"), ("readingPosition", "anchorID"),
                    ("post", "id"),
                ] {
                    try db.execute(
                        sql: "DELETE FROM \(table) WHERE context = ? AND \(column) = ?",
                        arguments: [context.key, removed])
                }
                try db.execute(
                    sql: """
                        UPDATE thread SET ancestors = '[]', descendants = '[]', isGone = 1
                        WHERE context = ? AND focusID = ?
                        """,
                    arguments: [context.key, removed])
            }
        }
    }

    /// Writes the records of `pages`, then sets the entries of `timeline` to `entryIDs` and its paging to `paging`.
    func write(
        pages: [PostPage],
        entryIDs: [String],
        paging: PagingState,
        of timeline: PublicTimeline,
        in context: ReaderContext
    ) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let posts = try pages.flatMap(\.posts).map { ($0, try encoder.encode($0)) }
        let accounts = try pages.flatMap(\.accounts).map { ($0, try encoder.encode($0)) }
        try await writer.write { db in
            try Self.replace(db, posts: posts, accounts: accounts, in: context)
            try db.execute(
                sql: "DELETE FROM timelineEntry WHERE context = ? AND timeline = ?",
                arguments: [context.key, timeline.rawValue])
            for (position, id) in entryIDs.enumerated() {
                try db.execute(
                    sql: "INSERT INTO timelineEntry (context, timeline, position, postID) VALUES (?, ?, ?, ?)",
                    arguments: [context.key, timeline.rawValue, position, id])
            }
            try db.execute(
                sql: """
                    INSERT OR REPLACE INTO timelineState (context, timeline, olderCursor, reachedEnd, isCutShort)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                arguments: [
                    context.key, timeline.rawValue, paging.olderCursor, paging.reachedEnd, paging.isCutShort,
                ])
        }
    }

    /// Writes the records of the post `postID` and of its thread, and the order of the thread.
    func write(thread: ThreadContext, post: PostPage, of postID: String, in context: ReaderContext) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let posts = try (post.posts + thread.posts).map { ($0, try encoder.encode($0)) }
        let accounts = try (post.accounts + thread.accounts).map { ($0, try encoder.encode($0)) }
        let ancestors = String(decoding: try encoder.encode(thread.ancestorIDs), as: UTF8.self)
        let descendants = String(decoding: try encoder.encode(thread.descendantIDs), as: UTF8.self)
        try await writer.write { db in
            try Self.replace(db, posts: posts, accounts: accounts, in: context)
            try db.execute(
                sql: """
                    INSERT OR REPLACE INTO thread (context, focusID, ancestors, descendants, isGone, readAt)
                    VALUES (?, ?, ?, ?, 0, ?)
                    """,
                arguments: [context.key, postID, ancestors, descendants, Date.now.timeIntervalSince1970])
        }
    }

    /// Writes the records of the reply `page`, and puts it into every stored thread that shows the post it replies to:
    /// after the replies that post already has, as the server orders them.
    func addReply(_ page: PostPage, in context: ReaderContext) async throws {
        guard let id = page.entryIDs.first, let parent = page.posts.first(where: { $0.id == id })?.inReplyToID
        else { return }
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let decoder = JSONDecoder()
        let posts = try page.posts.map { ($0, try encoder.encode($0)) }
        let accounts = try page.accounts.map { ($0, try encoder.encode($0)) }
        try await writer.write { db in
            try Self.replace(db, posts: posts, accounts: accounts, in: context)
            let threads = try Row.fetchAll(
                db,
                sql: """
                    SELECT focusID, descendants FROM thread WHERE context = ? AND isGone = 0 AND (
                        focusID = ? OR EXISTS (SELECT 1 FROM json_each(descendants) d WHERE d.value = ?))
                    """, arguments: [context.key, parent, parent])
            for thread in threads {
                let focus: String = thread["focusID"]
                let json: String = thread["descendants"]
                var ids = try decoder.decode([String].self, from: Data(json.utf8))
                guard focus != id, !ids.contains(id) else { continue }
                let known = try Self.fetchPosts(db, ids: ids, context: context, decoder: decoder, reusing: nil)
                let parents = Dictionary(known.map { ($0.id, $0.inReplyToID) }, uniquingKeysWith: { first, _ in first })
                ids.insert(id, at: Self.end(ofReplies: parent, in: ids, parents: parents))
                try db.execute(
                    sql: "UPDATE thread SET descendants = ? WHERE context = ? AND focusID = ?",
                    arguments: [String(decoding: try encoder.encode(ids), as: UTF8.self), context.key, focus])
            }
        }
    }

    /// Where the replies of `parent`, and the replies to those, end in the descendants `ids`.
    private static func end(ofReplies parent: String, in ids: [String], parents: [String: String?]) -> Int {
        guard let start = ids.firstIndex(of: parent) else { return ids.count }
        var branch: Set = [parent]
        var end = start + 1
        while end < ids.count, let above = parents[ids[end]] ?? nil, branch.contains(above) {
            branch.insert(ids[end])
            end += 1
        }
        return end
    }

    /// Records that the post `postID` is gone or that the reader may not see it.
    func writeGone(_ postID: String, in context: ReaderContext) async throws {
        try await writer.write { db in
            try db.execute(
                sql: """
                    INSERT OR REPLACE INTO thread (context, focusID, ancestors, descendants, isGone, readAt)
                    VALUES (?, ?, '[]', '[]', 1, ?)
                    """,
                arguments: [context.key, postID, Date.now.timeIntervalSince1970])
        }
    }

    func saveReadingPosition(
        _ position: ReadingPosition?,
        of timeline: PublicTimeline,
        in context: ReaderContext
    ) async throws {
        try await writer.write { db in
            if let position {
                try db.execute(
                    sql: """
                        INSERT OR REPLACE INTO readingPosition (context, timeline, anchorID, offset)
                        VALUES (?, ?, ?, ?)
                        """,
                    arguments: [context.key, timeline.rawValue, position.anchorID, position.offset])
            } else {
                try db.execute(
                    sql: "DELETE FROM readingPosition WHERE context = ? AND timeline = ?",
                    arguments: [context.key, timeline.rawValue])
            }
        }
    }

    /// Deletes every record of `context`: the posts, accounts, timelines, threads and screen state it keyed.
    func forget(_ context: ReaderContext) async throws {
        try await writer.write { db in
            for table in [
                "account", "post", "timelineEntry", "timelineState", "readingPosition", "postDisplay", "thread",
                "notification", "notificationState", "socialEntry", "socialState",
                "socialRecord",
            ] {
                try db.execute(sql: "DELETE FROM \(table) WHERE context = ?", arguments: [context.key])
            }
        }
    }

    /// Keeps at most `maxEntries` entries of each list, the newest, and the `maxThreads` threads and the feeds of each
    /// context read last, and deletes the posts and accounts that nothing uses. A timeline cut short pages no further
    /// back until it is replaced (ADR-0008 §3). The blocks, the mutes and the muted servers stay: they decide what is
    /// shown.
    ///
    /// `kept` names the entries where readers are, and the posts whose threads are open. A list with a reader past the
    /// first half of its limit stays whole, so that no cut comes near them, and so do those threads. With `context`,
    /// only what belongs to it is cut.
    func prune(
        maxEntries: Int, maxThreads: Int = TimelineStore.maxThreads, keeping kept: Set<String> = [],
        in context: ReaderContext? = nil
    ) async throws {
        let encoded = String(decoding: try JSONEncoder().encode(kept), as: UTF8.self)
        try await writer.write { db in
            let limit = Limit(entries: maxEntries, kept: kept, context: context?.key)
            try db.execute(
                sql: """
                    DELETE FROM thread WHERE (? IS NULL OR context = ?) AND (
                        SELECT COUNT(*) FROM thread t
                        WHERE t.context = thread.context AND t.readAt > thread.readAt) >= ?
                    AND focusID NOT IN (SELECT value FROM json_each(?))
                    """,
                arguments: [context?.key, context?.key, maxThreads, encoded])
            for timeline in try Self.cut("timelineEntry", by: "timeline", id: "postID", to: limit, db) {
                try db.execute(
                    sql: """
                        UPDATE timelineState SET olderCursor = NULL, reachedEnd = 1, isCutShort = 1
                        WHERE context = ? AND timeline = ?
                        """, arguments: [timeline.context, timeline.name])
            }
            for list in try Self.cut("notification", by: nil, id: "id", to: limit, db) {
                try db.execute(
                    sql: "UPDATE notificationState SET olderCursor = NULL WHERE context = ?", arguments: [list.context])
            }
            try db.execute(
                sql: """
                    DELETE FROM socialState WHERE rowid IN (
                        SELECT id FROM (
                            SELECT rowid AS id, ROW_NUMBER() OVER (PARTITION BY context ORDER BY readAt DESC) AS rank
                            FROM socialState
                        ) WHERE rank > 24)
                    AND (? IS NULL OR context = ?)
                    AND NOT EXISTS (
                        SELECT 1 FROM socialEntry e WHERE e.context = socialState.context AND e.feed = socialState.feed
                        AND e.id IN (SELECT value FROM json_each(?)))
                    """, arguments: [context?.key, context?.key, encoded])
            for feed in try Self.cut("socialEntry", by: "feed", id: "id", to: limit, db) {
                try db.execute(
                    sql: "UPDATE socialState SET olderCursor = NULL WHERE context = ? AND feed = ?",
                    arguments: [feed.context, feed.name])
            }
            try db.execute(
                sql: """
                    DELETE FROM socialRecord WHERE rowid IN (
                        SELECT id FROM (
                            SELECT rowid AS id,
                                ROW_NUMBER() OVER (PARTITION BY context, kind ORDER BY readAt DESC) AS rank
                            FROM socialRecord
                            WHERE kind <> ? AND NOT (kind = ? AND (
                                json_extract(CAST(record AS TEXT), '$.blocking')
                                OR json_extract(CAST(record AS TEXT), '$.muting')))
                        ) WHERE rank > ?)
                    AND (? IS NULL OR context = ?)
                    """,
                arguments: [
                    SocialRecordKind.mutedServers.rawValue, SocialRecordKind.relationship.rawValue, maxEntries,
                    context?.key, context?.key,
                ])
            try db.execute(
                sql: """
                    DELETE FROM post WHERE (? IS NULL OR context = ?) AND NOT EXISTS (
                        SELECT 1 FROM socialEntry s WHERE s.context = post.context AND s.postID = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM socialEntry s JOIN post b ON b.context = s.context AND b.id = s.postID
                        WHERE b.context = post.context AND b.boostOf = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM notification n WHERE n.context = post.context AND n.postID = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM notification n JOIN post b ON b.context = n.context AND b.id = n.postID
                        WHERE b.context = post.context AND b.boostOf = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM timelineEntry e WHERE e.context = post.context AND e.postID = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM timelineEntry e JOIN post b ON b.context = e.context AND b.id = e.postID
                        WHERE b.context = post.context AND b.boostOf = post.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM thread t WHERE t.context = post.context AND (
                            t.focusID = post.id
                            OR EXISTS (SELECT 1 FROM json_each(t.ancestors) a WHERE a.value = post.id)
                            OR EXISTS (SELECT 1 FROM json_each(t.descendants) d WHERE d.value = post.id)))
                    """, arguments: [context?.key, context?.key])
            try db.execute(
                sql: """
                    DELETE FROM account WHERE (? IS NULL OR context = ?) AND NOT EXISTS (
                        SELECT 1 FROM socialEntry s JOIN json_each(s.actors) actor
                        WHERE s.context = account.context AND actor.value = account.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM notification n WHERE n.context = account.context AND n.accountID = account.id)
                    AND NOT EXISTS (
                        SELECT 1 FROM post p WHERE p.context = account.context AND p.accountID = account.id)
                    """, arguments: [context?.key, context?.key])
            try db.execute(
                sql: """
                    DELETE FROM postDisplay WHERE NOT EXISTS (
                        SELECT 1 FROM post p WHERE p.context = postDisplay.context AND p.id = postDisplay.postID)
                    """)
        }
    }

    private struct Limit {
        let entries: Int
        let kept: Set<String>
        let context: String?
    }

    /// Cuts each list of `table`, which `column` tells apart within a context, and returns those that were cut.
    private static func cut(
        _ table: String, by column: String?, id: String, to limit: Limit, _ db: Database
    ) throws -> [(context: String, name: String?)] {
        let list = column.map { ["context", $0] } ?? ["context"]
        let same = list.map { "\($0) = ?" }.joined(separator: " AND ")
        let long = try Row.fetchAll(
            db,
            sql: """
                SELECT \(list.joined(separator: ", ")) FROM \(table) WHERE ? IS NULL OR context = ?
                GROUP BY \(list.joined(separator: ", ")) HAVING COUNT(*) > ?
                """, arguments: [limit.context, limit.context, limit.entries])
        return try long.compactMap { row in
            let name: String? = column.flatMap { row[$0] }
            let arguments = StatementArguments([row["context"] as String] + (name.map { [$0] } ?? []))
            // Live inserts use negative positions and deletions leave holes. Count actual entries.
            let past = "SELECT rowid FROM \(table) WHERE \(same) ORDER BY position LIMIT -1 OFFSET ?"
            if !limit.kept.isEmpty {
                let far = try String.fetchAll(
                    db, sql: "SELECT \(id) FROM \(table) WHERE rowid IN (\(past))",
                    arguments: arguments + [limit.entries / 2])
                guard limit.kept.isDisjoint(with: far) else { return nil }
            }
            try db.execute(
                sql: "DELETE FROM \(table) WHERE rowid IN (\(past))", arguments: arguments + [limit.entries])
            return (row["context"], name)
        }
    }
}

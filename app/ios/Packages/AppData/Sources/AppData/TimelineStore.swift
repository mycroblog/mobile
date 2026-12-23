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
    let journal = WriteJournal()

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

    /// Writes in one transaction. One that has begun ends, also when the task that asked for it is cancelled meanwhile:
    /// the database would undo it, and the journal would go on saying that it was written.
    func transaction<Value: Sendable>(_ updates: @escaping @Sendable (Database) throws -> Value) async throws -> Value {
        try Task.checkCancellation()
        return try await Task { [writer] in try await writer.write(updates) }.value
    }

    func saveDisplayState(_ state: PostDisplayState, of postID: String, in context: ReaderContext) async throws {
        try await transaction { db in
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
        try await writer.read { db in try Self.pagingState(db, of: timeline, in: context) }
    }

    private static func pagingState(
        _ db: Database, of timeline: PublicTimeline, in context: ReaderContext
    ) throws -> PagingState? {
        try Row.fetchOne(
            db,
            sql: "SELECT olderCursor, reachedEnd, isCutShort FROM timelineState WHERE context = ? AND timeline = ?",
            arguments: [context.key, timeline.rawValue]
        ).map {
            PagingState(olderCursor: $0["olderCursor"], reachedEnd: $0["reachedEnd"], isCutShort: $0["isCutShort"])
        }
    }

    /// Writes the records of an event or of an action of the reader, or, with `asked`, those of the answer to a request
    /// made then: it leaves what is newer as it is, and what was deleted since stays deleted.
    func replace(
        _ db: Database, posts: [(Post, Data)], accounts: [(Account, Data)], asked: Int? = nil,
        in context: ReaderContext
    ) throws {
        func takes(_ part: WriteJournal.Part) -> Bool {
            guard let asked else {
                journal.wrote(part, in: context)
                return true
            }
            guard !journal.isNewer(part, than: asked, in: context) else { return false }
            journal.answered(part, asked: asked, in: context)
            return true
        }
        for (post, record) in posts where !isRemoved(post, since: asked, in: context) && takes(.post(post.id)) {
            try db.execute(
                sql: "INSERT OR REPLACE INTO post (context, id, accountID, boostOf, record) VALUES (?, ?, ?, ?, ?)",
                arguments: [context.key, post.id, post.accountID, post.boostOf, record])
        }
        for (account, record) in accounts where takes(.account(account.id)) {
            try db.execute(
                sql: "INSERT OR REPLACE INTO account (context, id, record) VALUES (?, ?, ?)",
                arguments: [context.key, account.id, record])
        }
        guard let asked else { return }
        for id in journal.removedPosts(since: asked, in: context) { try clearQuotes(db, source: id, in: context) }
    }

    /// Whether `post`, or the post it boosts, was deleted after `asked`.
    func isRemoved(_ post: Post, since asked: Int?, in context: ReaderContext) -> Bool {
        guard let asked else { return false }
        return [post.id, post.boostOf].compactMap(\.self)
            .contains { journal.isRemoved(.post($0), since: asked, in: context) }
    }

    /// The same for the entry `id` that shows `post`, which is a boost of it when the two differ.
    func isRemoved(_ post: Post, id: String, since asked: Int, in context: ReaderContext) -> Bool {
        isRemoved(post, since: asked, in: context) || journal.isRemoved(.post(id), since: asked, in: context)
    }

    /// The entries of `page` whose posts are still there, by what was deleted after `asked`.
    func remaining(_ page: PostPage, since asked: Int, in context: ReaderContext) -> [String] {
        let removed = Set(page.posts.filter { isRemoved($0, since: asked, in: context) }.map(\.id))
        return page.entryIDs.filter { !removed.contains($0) }
    }

    /// A live edit replaces the canonical records only. A new entry goes before the first position, leaving
    /// older cursors and the order of already known entries intact, even when a catch-up page included it.
    /// While the timeline is on hold, an entry of the stream waits in the journal. The reader's `own` post never does.
    func receive(
        _ page: PostPage, addingTo timeline: PublicTimeline?, own: Bool = false, in context: ReaderContext
    ) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let posts = try page.posts.map { ($0, try encoder.encode($0)) }
        let accounts = try page.accounts.map { ($0, try encoder.encode($0)) }
        try await transaction { [self] db in
            if timeline == nil {
                guard let id = page.entryIDs.first,
                    try String.fetchOne(
                        db, sql: "SELECT id FROM post WHERE context = ? AND id = ?",
                        arguments: [context.key, id]) != nil
                else { return }
            }
            try replace(db, posts: posts, accounts: accounts, in: context)
            guard let timeline else { return }
            for id in page.entryIDs.reversed() {
                if own {
                    journal.addedOwn(id, to: timeline.rawValue, in: context)
                } else if journal.holds(id, for: timeline.rawValue, in: context) {
                    continue
                }
                try db.execute(
                    sql: """
                        INSERT INTO timelineEntry (context, timeline, position, postID)
                        SELECT ?, ?, COALESCE(MIN(position), 1) - 1, ? FROM timelineEntry
                        WHERE context = ? AND timeline = ?
                        HAVING COUNT(CASE WHEN postID = ? THEN 1 END) = 0
                        """,
                    arguments: [context.key, timeline.rawValue, id, context.key, timeline.rawValue, id])
                if db.changesCount > 0 { journal.wrote(.entry(timeline.rawValue, id), in: context) }
            }
        }
    }

    /// The embedded preview belongs to its quoting post and may be the only copy of a deleted source.
    private func clearQuotes(_ db: Database, source: String?, in context: ReaderContext) throws {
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
            journal.wrote(.post(post.id), in: context)
        }
    }

    /// Only the server knows which quote previews a new keyword filter matches: none shows until it is read again.
    func expireQuotes(in context: ReaderContext) async throws {
        try await transaction { [self] db in try clearQuotes(db, source: nil, in: context) }
    }

    /// Drop the post and all its boosts from every list in this account. A thread opened on the deleted
    /// post becomes unavailable. Other threads resolve their IDs against the remaining post records.
    func deletePost(_ id: String, in context: ReaderContext) async throws {
        try await transaction { [self] db in
            try clearQuotes(db, source: id, in: context)
            let boosts = try String.fetchAll(
                db, sql: "SELECT id FROM post WHERE context = ? AND boostOf = ?", arguments: [context.key, id])
            for removed in [id] + boosts {
                journal.removed(.post(removed), in: context)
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

    /// The answer to a refresh: its pages, and where they met the list as it was `before`.
    struct Refresh: Sendable {
        let pages: [PostPage]
        let before: [String]
        let metAt: Int?

        var cursor: String? { pages.last?.nextCursor }
        /// What of the list `before` the pages take the place of. At the end of the server's list nothing older
        /// survives, and a list they do not meet leaves a gap.
        var covered: ArraySlice<String> {
            guard cursor != nil, let metAt else { return before[...] }
            return before[...metAt]
        }
    }

    /// Writes the pages of a refresh of `timeline` that began at `asked`. What arrived since stays above them, and what
    /// a block or a mute hides stays in its place.
    func write(_ refresh: Refresh, of timeline: PublicTimeline, asked: Int, in context: ReaderContext) async throws {
        let (posts, accounts) = try Self.encoded(refresh.pages)
        let name = timeline.rawValue
        try await transaction { [self] db in
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            guard !journal.isNewer(.order(name), than: asked, in: context) else { return }
            journal.answered(.order(name), asked: asked, in: context)
            var seen = Set<String>()
            let answered = refresh.pages.flatMap { remaining($0, since: asked, in: context) }
                .filter { seen.insert($0).inserted }
            let current = try Self.entryIDs(db, timeline: timeline, context: context)
            let new = Set(journal.arrivals(in: name, since: asked, in: context))
                .union(journal.ownPosts(in: name, of: context))
            journal.joinOwn(to: name, asked: asked, in: context)
            let released = journal.release(name, asked: asked, in: context).map(\.id)
            let stored = Set(
                try Self.fetchPosts(db, ids: released, context: context, decoder: JSONDecoder(), reusing: nil).map(\.id)
            )
            let held = released.filter { stored.contains($0) && !seen.contains($0) }
            let arrived = held + current.filter { new.contains($0) && !seen.contains($0) && !held.contains($0) }
            let covered = Set(refresh.covered)
            let older =
                refresh.cursor == nil || refresh.metAt == nil
                ? [] : current.filter { !covered.contains($0) && !new.contains($0) && !seen.contains($0) }
            let hidden = try Self.hiddenIDs(db, of: timeline, in: context).subtracting(arrived)
            let entries =
                arrived + Self.keeping(hidden, of: current.filter { covered.contains($0) }, in: answered) + older
            let paging = older.isEmpty ? nil : try Self.pagingState(db, of: timeline, in: context)
            try Self.write(
                db, entryIDs: entries,
                paging: paging ?? .init(olderCursor: refresh.cursor, reachedEnd: refresh.cursor == nil),
                of: timeline, in: context)
        }
    }

    /// Writes the `page` older than `cursor` under the entries of `timeline`, unless the list was replaced since
    /// `asked`.
    func writeOlder(
        _ page: PostPage, than cursor: String, of timeline: PublicTimeline, asked: Int, in context: ReaderContext
    ) async throws {
        let (posts, accounts) = try Self.encoded([page])
        try await transaction { [self] db in
            guard try Self.pagingState(db, of: timeline, in: context)?.olderCursor == cursor else { return }
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            let current = try Self.entryIDs(db, timeline: timeline, context: context)
            var seen = Set(current)
            let older = remaining(page, since: asked, in: context).filter { seen.insert($0).inserted }
            try Self.write(
                db, entryIDs: current + older,
                paging: .init(olderCursor: page.nextCursor, reachedEnd: page.nextCursor == nil),
                of: timeline, in: context)
        }
    }

    private static func encoded(_ pages: [PostPage]) throws -> (posts: [(Post, Data)], accounts: [(Account, Data)]) {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return (
            try pages.flatMap(\.posts).map { ($0, try encoder.encode($0)) },
            try pages.flatMap(\.accounts).map { ($0, try encoder.encode($0)) }
        )
    }

    private static func write(
        _ db: Database, entryIDs: [String], paging: PagingState, of timeline: PublicTimeline, in context: ReaderContext
    ) throws {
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
            arguments: [context.key, timeline.rawValue, paging.olderCursor, paging.reachedEnd, paging.isCutShort])
    }

    /// Writes the records of the post `postID` and of its thread, and the order of the thread, as they were asked for at
    /// `asked`. A reply that came since stays in it.
    func write(
        thread: ThreadContext, post: PostPage, of postID: String, asked: Int, in context: ReaderContext
    ) async throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let around = PostPage(
            posts: thread.posts, accounts: thread.accounts, entryIDs: thread.ancestorIDs + thread.descendantIDs,
            nextCursor: nil)
        let (posts, accounts) = try Self.encoded([post, around])
        let name = Self.threadName(postID)
        try await transaction { [self] db in
            try replace(db, posts: posts, accounts: accounts, asked: asked, in: context)
            guard !journal.isNewer(.order(name), than: asked, in: context),
                !journal.isRemoved(.post(postID), since: asked, in: context)
            else { return }
            journal.answered(.order(name), asked: asked, in: context)
            let remaining = Set(remaining(around, since: asked, in: context))
            let lists = try [thread.ancestorIDs, thread.descendantIDs].map { ids in
                String(decoding: try encoder.encode(ids.filter(remaining.contains)), as: UTF8.self)
            }
            try db.execute(
                sql: """
                    INSERT OR REPLACE INTO thread (context, focusID, ancestors, descendants, isGone, readAt)
                    VALUES (?, ?, ?, ?, 0, ?)
                    """,
                arguments: [context.key, postID, lists[0], lists[1], Date.now.timeIntervalSince1970])
            let replies = journal.arrivals(in: name, since: asked, in: context)
            let known = try Self.fetchPosts(db, ids: replies, context: context, decoder: JSONDecoder(), reusing: nil)
            for id in replies {
                guard let parent = known.first(where: { $0.id == id })?.inReplyToID else { continue }
                try insertReply(db, id, to: parent, inThreadOf: postID, in: context)
            }
        }
    }

    private static func threadName(_ postID: String) -> String { "thread:" + postID }

    /// Writes the records of the reply `page`, and puts it into every stored thread that shows the post it replies to:
    /// after the replies that post already has, as the server orders them.
    func addReply(_ page: PostPage, in context: ReaderContext) async throws {
        guard let id = page.entryIDs.first, let parent = page.posts.first(where: { $0.id == id })?.inReplyToID
        else { return }
        let (posts, accounts) = try Self.encoded([page])
        try await transaction { [self] db in
            try replace(db, posts: posts, accounts: accounts, in: context)
            let threads = try String.fetchAll(
                db,
                sql: """
                    SELECT focusID FROM thread WHERE context = ? AND isGone = 0 AND (
                        focusID = ? OR EXISTS (SELECT 1 FROM json_each(descendants) d WHERE d.value = ?))
                    """, arguments: [context.key, parent, parent])
            for focus in threads where focus != id {
                try insertReply(db, id, to: parent, inThreadOf: focus, in: context)
                journal.wrote(.entry(Self.threadName(focus), id), in: context)
            }
        }
    }

    private func insertReply(
        _ db: Database, _ id: String, to parent: String, inThreadOf focus: String, in context: ReaderContext
    ) throws {
        let decoder = JSONDecoder()
        guard
            let json = try String.fetchOne(
                db, sql: "SELECT descendants FROM thread WHERE context = ? AND focusID = ?",
                arguments: [context.key, focus])
        else { return }
        var ids = try decoder.decode([String].self, from: Data(json.utf8))
        guard !ids.contains(id) else { return }
        let known = try Self.fetchPosts(db, ids: ids, context: context, decoder: decoder, reusing: nil)
        let parents = Dictionary(known.map { ($0.id, $0.inReplyToID) }, uniquingKeysWith: { first, _ in first })
        ids.insert(id, at: Self.end(ofReplies: parent, in: ids, parents: parents))
        try db.execute(
            sql: "UPDATE thread SET descendants = ? WHERE context = ? AND focusID = ?",
            arguments: [String(decoding: try JSONEncoder().encode(ids), as: UTF8.self), context.key, focus])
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

    /// Records that the post `postID` is gone or that the reader may not see it, as the server said to who asked at
    /// `asked`.
    func writeGone(_ postID: String, asked: Int, in context: ReaderContext) async throws {
        let name = Self.threadName(postID)
        try await transaction { [self] db in
            guard !journal.isNewer(.order(name), than: asked, in: context) else { return }
            journal.answered(.order(name), asked: asked, in: context)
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
        try await transaction { db in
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
        try await transaction { db in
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
        try await transaction { db in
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

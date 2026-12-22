// Whom the reader blocked or muted, and which servers, as far as the store knows it: it decides what of the stored
// timelines and notifications is shown, as the server decides it for a page it answers. The records themselves stay.
import API
import Domain
import Foundation
import GRDB

struct Exclusions: Sendable {
    /// Which posts of a muted server a list leaves out.
    enum Place: Sendable {
        /// Home and the lists show whom the reader follows, on a muted server or not, but no boosts of its posts.
        case followed
        case open
    }

    private var blocked = Set<String>()
    /// The muted accounts, and whether the mute hides their notifications.
    private var muted: [String: Bool] = [:]
    /// The accounts known to be neither blocked nor muted. Of every other one the store knows nothing.
    private var cleared = Set<String>()
    private var servers: [String]
    private let readerID: String?

    var isEmpty: Bool { blocked.isEmpty && muted.isEmpty && servers.isEmpty }

    init(_ db: Database, in context: ReaderContext, now: Date = .now) throws {
        readerID = context.accountID
        servers = try String.fetchAll(
            db, sql: "SELECT lower(id) FROM socialRecord WHERE context = ? AND kind = ?",
            arguments: [context.key, SocialRecordKind.mutedServers.rawValue])
        let rows = try Row.fetchAll(
            db,
            sql: """
                SELECT id, json_extract(record, '$.blocking') AS blocking, json_extract(record, '$.muting') AS muting,
                    json_extract(record, '$.mute.hideNotifications') AS silenced,
                    json_extract(record, '$.mute.expiresAt') AS ends
                FROM (SELECT id, CAST(record AS TEXT) AS record FROM socialRecord WHERE context = ? AND kind = ?)
                """, arguments: [context.key, SocialRecordKind.relationship.rawValue])
        for row in rows {
            let id: String = row["id"]
            let isBlocked: Bool? = row["blocking"]
            let isMuted: Bool? = row["muting"]
            let silenced: Bool? = row["silenced"]
            let ends: Double? = row["ends"]
            if isBlocked == true {
                blocked.insert(id)
            } else if isMuted != true || (ends.map { $0 <= now.timeIntervalSinceReferenceDate } ?? false) {
                cleared.insert(id)
            } else if let silenced {
                muted[id] = silenced
            }
        }
    }

    private func names(_ account: Account) -> Bool {
        blocked.contains(account.id) || muted[account.id] != nil
    }

    private func mutesServer(of account: Account) -> Bool {
        guard !servers.isEmpty, let host = account.server?.lowercased() else { return false }
        return servers.contains { host == $0 || host.hasSuffix("." + $0) }
    }

    /// Whether a list at `place` leaves `item` out.
    func hides(_ item: TimelineItem, at place: Place) -> Bool {
        if names(item.author) { return true }
        guard let booster = item.boostedBy else {
            // Home shows a post of someone the reader does not follow for its hashtags, as an open list does.
            let isOpen = place == .open || item.post.followedTags?.isEmpty == false
            return isOpen && mutesServer(of: item.author)
        }
        return names(booster) || (booster.id != readerID && mutesServer(of: item.author))
    }

    func hidesNotification(from account: Account) -> Bool {
        blocked.contains(account.id) || muted[account.id] == true || mutesServer(of: account)
    }

    /// `item` with its quote in the state that the server would give it now.
    func applied(to item: TimelineItem) -> TimelineItem {
        guard let quote = item.post.quote, let author = quote.author, author.id != readerID else { return item }
        var shown = quote
        if blocked.contains(author.id) {
            shown = PostQuote(state: "blocked_account")
        } else if muted[author.id] != nil {
            shown = quote.inState("muted_account")
        } else if mutesServer(of: author) {
            shown = quote.inState("blocked_domain")
        } else if quote.state == "muted_account", cleared.contains(author.id) {
            shown = quote.inState("accepted")
        }
        guard shown != quote else { return item }
        var item = item
        item.post.quote = shown
        item.post.actions?.quoteState = shown.state
        item.post.actions?.quotedPostID = shown.postID
        return item
    }
}

extension SocialFeed {
    /// Where the feed stands as a timeline, or nil when it shows what the server answered: a profile, a board, the
    /// posts the reader saved.
    var place: Exclusions.Place? {
        switch self {
        case .list: .followed
        case .hashtag, .posts: .open
        default: nil
        }
    }
}

extension PublicTimeline {
    var place: Exclusions.Place { self == .home ? .followed : .open }
}

extension TimelineStore {
    /// What `fetch` reads of `context`, now and after every change. The end of a mute is such a change.
    func observe<Value: Equatable & Sendable>(
        in context: ReaderContext, _ fetch: @escaping @Sendable (Database) throws -> Value
    ) -> AsyncThrowingStream<Value, any Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                async let _ = self.watchMutes(in: context)
                do {
                    let observation = ValueObservation.tracking(fetch).removeDuplicates()
                    for try await value in observation.values(in: self.writer) { continuation.yield(value) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Records the end of each mute of `context` when it comes, until the task is cancelled.
    private func watchMutes(in context: ReaderContext) async {
        let ends = ValueObservation.tracking { db in
            try Double.fetchOne(
                db,
                sql: """
                    SELECT MIN(json_extract(CAST(record AS TEXT), '$.mute.expiresAt')) FROM socialRecord
                    WHERE context = ? AND kind = ? AND json_extract(CAST(record AS TEXT), '$.muting')
                    """, arguments: [context.key, SocialRecordKind.relationship.rawValue])
        }.removeDuplicates()
        var waiting: Task<Void, any Error>?
        defer { waiting?.cancel() }
        do {
            for try await end in ends.values(in: writer) {
                waiting?.cancel()
                guard let end else { continue }
                waiting = Task { try await self.endMutes(at: Date(timeIntervalSinceReferenceDate: end), in: context) }
            }
        } catch {}
    }

    private func endMutes(at end: Date, in context: ReaderContext) async throws {
        // The clock of the device may have been set back meanwhile.
        while end > .now { try await Task.sleep(for: .seconds(end.timeIntervalSinceNow)) }
        try await writer.write { db in
            try db.execute(
                sql: """
                    UPDATE socialRecord SET record = CAST(json_remove(
                        json_set(CAST(record AS TEXT), '$.muting', json('false')), '$.mute') AS BLOB)
                    WHERE context = ? AND kind = ? AND json_extract(CAST(record AS TEXT), '$.muting')
                        AND json_extract(CAST(record AS TEXT), '$.mute.expiresAt') <= ?
                    """,
                arguments: [
                    context.key, SocialRecordKind.relationship.rawValue, end.timeIntervalSinceReferenceDate,
                ])
        }
    }

    /// The settings that the store knows of the mute of the account `id`.
    static func mute(_ db: Database, of id: String, in context: ReaderContext) throws -> MuteDetails? {
        let known = try socialRecords(db, .relationship, id: id, as: Relationship.self, in: context).first?.value
        return known?.muting == true ? known?.mute : nil
    }

    /// The accounts that the store knows as blocked or muted, and the muted servers.
    func excluded(in context: ReaderContext) async throws -> (accounts: [String], servers: [String]) {
        try await writer.read { db in
            let known = try Self.socialRecords(db, .relationship, id: nil, as: Relationship.self, in: context)
            let servers = try Self.socialRecords(db, .mutedServers, id: nil, as: MutedDomain.self, in: context)
            return (known.filter { $0.value.blocking || $0.value.muting }.map(\.id), servers.map(\.id))
        }
    }

    /// The entries of `timeline` that a block or a mute hides now.
    func hiddenIDs(of timeline: PublicTimeline, in context: ReaderContext) async throws -> Set<String> {
        try await writer.read { db in
            let exclusions = try Exclusions(db, in: context)
            guard !exclusions.isEmpty else { return [] }
            let ids = try Self.entryIDs(db, timeline: timeline, context: context)
            let (posts, accounts) = try Self.records(db, ids: ids, context: context)
            let items = ids.compactMap { TimelineItem(id: $0, posts: posts, accounts: accounts) }
            return Set(items.filter { exclusions.hides($0, at: timeline.place) }.map(\.id))
        }
    }

    /// The entries that the server answered, `fresh`, with those of `stored` that it left out because they are
    /// `hidden`: each stays after the entry it followed, so that it shows again when the block or the mute ends.
    static func keeping(_ hidden: Set<String>, of stored: some Collection<String>, in fresh: [String]) -> [String] {
        guard !hidden.isEmpty else { return fresh }
        let answered = Set(fresh)
        // Those above every stored entry that the server still answers go before the first of them.
        guard let next = stored.first(where: answered.contains) else { return fresh + stored.filter(hidden.contains) }
        var above: [String] = []
        var following: [String: [String]] = [:]
        var previous: String?
        for id in stored {
            if answered.contains(id) {
                previous = id
            } else if hidden.contains(id) {
                if let previous { following[previous, default: []].append(id) } else { above.append(id) }
            }
        }
        return fresh.flatMap { id in (id == next ? above : []) + [id] + (following[id] ?? []) }
    }
}

/// Reads again what the store knows of the blocks, the mutes and the muted servers.
public protocol ExclusionSource: TimelineSource {
    func relationships(_ ids: [String], in context: ReaderContext) async throws -> [String: Relationship]
    func mutedServers(in context: ReaderContext) async throws -> [String]
}

extension RemoteTimelineSource: ExclusionSource {
    public func relationships(_ ids: [String], in context: ReaderContext) async throws -> [String: Relationship] {
        try await client(of: context).relationships(ids)
    }

    public func mutedServers(in context: ReaderContext) async throws -> [String] {
        let client = client(of: context)
        var result: [String] = []
        var cursor: String?
        while true {
            let page = try await client.mutedDomains(cursor: cursor)
            result += page.items.map(\.domain)
            guard let next = page.cursor, next != cursor else { return result }
            cursor = next
        }
    }
}

extension TimelineSync {
    /// The stream tells nothing of a block or a mute that ended on another device, so what the store knows is read
    /// again on each connection. When that fails, it stays as it is until the next one.
    func refreshExclusions(in context: ReaderContext) async {
        guard let source = source as? any ExclusionSource, let known = try? await store.excluded(in: context) else {
            return
        }
        let start = Date.now
        if !known.accounts.isEmpty, let answer = try? await source.relationships(known.accounts, in: context) {
            let records = answer.map { SocialRecord(id: $0.key, value: $0.value) }
            try? await updates.run { [store] in
                try await store.saveSocial(
                    records, as: .relationship, replacing: false, unlessSavedSince: start, in: context)
            }
        }
        if !known.servers.isEmpty, let muted = try? await source.mutedServers(in: context) {
            let ended = Set(known.servers).subtracting(muted)
            try? await updates.run { [store] in
                for server in ended {
                    try await store.forgetSocial(.mutedServers, id: server, unlessSavedSince: start, in: context)
                }
            }
        }
    }
}

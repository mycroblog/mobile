import Domain
import Foundation
import Observation

/// A short or even empty page may still have a cursor after the server filters blocked accounts.
@Observable
final class PagedRows<Item: Identifiable & Sendable> {
    private(set) var items: [Item] = []
    private(set) var cursor: String?
    private(set) var loading = false
    private(set) var error: String?
    private(set) var retryMore = false
    /// The pages read since the last refresh.
    private(set) var pages = 0
    private var generation = 0
    /// Grows when the list is emptied for another question.
    private(set) var question = 0
    /// The pages the list had when its place was kept, until they are read again.
    private var keptPages = 1
    /// What was removed during the last request, whose answer may still have it.
    @ObservationIgnored private var removed = Set<Item.ID>()

    /// With `keepingLength`, a refresh reads as many pages as were loaded, so that it does not cut the list.
    func load(
        more: Bool = false, keepingLength: Bool = false, fetch: (String?) async throws -> ItemsPage<Item>
    ) async {
        if more && (loading || cursor == nil) { return }
        generation += 1
        let request = generation
        loading = true
        removed = []
        error = nil
        retryMore = more
        defer { if request == generation { loading = false } }
        do {
            var page = try await fetch(more ? cursor : nil)
            var read = 1
            while !more, read < max(keepingLength ? pages : 1, keptPages), let next = page.cursor {
                let older = try await fetch(next)
                page = ItemsPage(page.items + older.items, cursor: older.cursor == next ? nil : older.cursor)
                read += 1
            }
            guard request == generation, !Task.isCancelled else { return }
            pages = more ? pages + 1 : read
            keptPages = 1
            if !more { items = [] }
            var ids = removed.union(items.map(\.id))
            items += page.items.filter { ids.insert($0.id).inserted }
            cursor = more && cursor == page.cursor ? nil : page.cursor
        } catch {
            guard request == generation, !Task.isCancelled else { return }
            if case TimelineLoadError.problem(_, let status) = error, status == 403 {
                items = []
                cursor = nil
            }
            self.error = socialError(error)
        }
    }

    /// Shows what the store has until the first page is read, which reads as many `pages` as the kept place needs.
    func show(stored: [Item], pages kept: Int? = nil) {
        guard pages == 0, items.isEmpty else { return }
        items = stored
        keptPages = min(kept ?? 1, SocialResults.maxPages)
    }

    /// Empties the list for another question, whose answer is loaded next.
    func reset() {
        generation += 1
        question += 1
        items = []
        cursor = nil
        loading = false
        error = nil
        retryMore = false
        pages = 0
        keptPages = 1
    }

    func replace(_ item: Item) {
        guard let index = items.firstIndex(where: { $0.id == item.id }) else { return }
        items[index] = item
    }

    func remove(_ id: Item.ID) {
        items.removeAll { $0.id == id }
        removed.insert(id)
    }

    /// Puts `item` first, in the place of the one it replaces.
    func add(_ item: Item) {
        remove(item.id)
        removed.remove(item.id)
        items.insert(item, at: 0)
    }
}

/// Which records of the store a paged list shows until the server answers, and writes when it did.
struct StoredRows<Item: Codable & Equatable & Identifiable & Sendable> where Item.ID == String {
    let kind: SocialRecordKind
    let id: String?
    /// The part of the records that the list shows, by name, or nil for all of them. Only a list of all is written.
    let part: String?
    let matches: (Item) -> Bool

    init(
        _ kind: SocialRecordKind, id: String? = nil, part: String? = nil,
        matches: @escaping (Item) -> Bool = { _ in true }
    ) {
        self.kind = kind
        self.id = id
        self.part = part
        self.matches = matches
    }

    /// The name of the list among those its screen can show.
    var name: String { [kind.rawValue, id, part].compactMap { $0 }.joined(separator: " ") }
}

extension PagedRows where Item: Codable & Equatable, Item.ID == String {
    /// Shows the stored rows while no page is read. `kept` is how many pages the place of the reader needs.
    func show(_ stored: StoredRows<Item>, of feeds: (any SocialFeeds)?, pages kept: Int? = nil) async {
        guard pages == 0, items.isEmpty, let feeds else { return }
        let asked = question
        do {
            for try await records in feeds.records(stored.kind, id: stored.id, as: Item.self) {
                guard asked == question, !Task.isCancelled else { return }
                return show(stored: records.map(\.value).filter(stored.matches), pages: kept)
            }
        } catch {}
    }

    func save(_ stored: StoredRows<Item>, to feeds: (any SocialFeeds)?, without gone: Set<String> = []) async {
        guard error == nil, pages > 0, stored.id == nil, stored.part == nil, !Task.isCancelled else { return }
        try? await feeds?.save(
            items.filter { !gone.contains($0.id) }.map { SocialRecord(id: $0.id, value: $0) }, as: stored.kind,
            replacing: true)
    }
}

/// One event as the store has it. The screens under the event's page each follow it on their own, so that what one of
/// them changes shows in the others.
@Observable
final class EventDetail {
    let id: String
    let client: any EventService
    private let feeds: (any SocialFeeds)?
    private(set) var event: EventInfo?
    /// The change on its way, which the controls that send others wait for.
    private(set) var sending: EventMutation?
    var busy: Bool { sending != nil }
    /// Grows whenever the lists under the event may have changed.
    private(set) var revision = 0
    var error: String?
    /// Grows with each change after the stored event, which an earlier read must not undo.
    private var changes = 0

    init(id: String, client: any EventService, feeds: (any SocialFeeds)? = nil) {
        self.id = id
        self.client = client
        self.feeds = feeds
    }

    /// Shows the stored event at once, reads it from the server beside that, and follows the store.
    func follow() async {
        async let current: Void = refresh()
        if let feeds {
            do {
                for try await records in feeds.records(.event, id: id, as: EventInfo.self) {
                    guard !Task.isCancelled else { break }
                    guard let stored = records.first?.value, stored != event else { continue }
                    if event != nil { changes += 1 }
                    event = stored
                    revision += 1
                }
            } catch {}
        }
        await current
    }

    func refresh() async {
        guard !busy else { return }
        let known = changes
        do {
            let value = try await client.event(id)
            guard !Task.isCancelled, changes == known, !busy else { return }
            if value == event { error = nil } else { await replace(with: value) }
        } catch {
            guard !Task.isCancelled else { return }
            if case TimelineLoadError.notFound = error {
                event = nil
                try? await feeds?.forget(.event, id: id)
            }
            self.error = socialError(error)
        }
    }

    func replace(with event: EventInfo) async {
        guard event.id == id else { return }
        self.event = event
        changes += 1
        revision += 1
        error = nil
        try? await feeds?.save([SocialRecord(id: id, value: event)], as: .event, replacing: false)
    }

    func perform(_ action: EventMutation) async throws {
        guard !busy else { throw CancellationError() }
        sending = action
        defer { sending = nil }
        let result = try await client.changeEvent(id, action, key: UUID().uuidString)
        if let result {
            await replace(with: result)
        } else {
            changes += 1
            revision += 1
            error = nil
        }
    }

    func submit(_ action: EventMutation) {
        Task {
            do { try await perform(action) } catch is CancellationError {} catch { self.error = socialError(error) }
        }
    }
}

/// A failed create can be retried with the very same key until its contents change.
struct EventCreation {
    private var saved: EventDraft?
    private var key = UUID().uuidString

    mutating func key(for draft: EventDraft) -> String {
        if draft != saved {
            saved = draft
            key = UUID().uuidString
        }
        return key
    }
}

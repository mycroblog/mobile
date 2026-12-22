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

    /// With `keepingLength`, a refresh reads as many pages as were loaded, so that it does not cut the list.
    func load(
        more: Bool = false, keepingLength: Bool = false, fetch: (String?) async throws -> ItemsPage<Item>
    ) async {
        if more && (loading || cursor == nil) { return }
        generation += 1
        let request = generation
        loading = true
        error = nil
        retryMore = more
        defer { if request == generation { loading = false } }
        do {
            var page = try await fetch(more ? cursor : nil)
            var read = 1
            while !more, keepingLength, read < pages, let next = page.cursor {
                let older = try await fetch(next)
                page = ItemsPage(page.items + older.items, cursor: older.cursor == next ? nil : older.cursor)
                read += 1
            }
            guard request == generation, !Task.isCancelled else { return }
            pages = more ? pages + 1 : read
            if !more { items = [] }
            var ids = Set(items.map(\.id))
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

    /// Empties the list for another question, whose answer is loaded next.
    func reset() {
        generation += 1
        items = []
        cursor = nil
        loading = false
        error = nil
        retryMore = false
        pages = 0
    }

    func replace(_ item: Item) {
        guard let index = items.firstIndex(where: { $0.id == item.id }) else { return }
        items[index] = item
    }

    func remove(_ id: Item.ID) {
        items.removeAll { $0.id == id }
    }

    /// Puts `item` first, in the place of the one it replaces.
    func add(_ item: Item) {
        remove(item.id)
        items.insert(item, at: 0)
    }
}

@Observable
final class EventDetail {
    let id: String
    let client: any EventService
    private(set) var event: EventInfo?
    /// The change on its way, which the controls that send others wait for.
    private(set) var sending: EventMutation?
    var busy: Bool { sending != nil }
    private(set) var revision = 0
    var error: String?

    init(id: String, client: any EventService) {
        self.id = id
        self.client = client
    }

    func refresh() async {
        guard !busy else { return }
        let known = revision
        do {
            let value = try await client.event(id)
            guard !Task.isCancelled, revision == known, !busy else { return }
            replace(with: value)
        } catch {
            if case TimelineLoadError.notFound = error { event = nil }
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    func replace(with event: EventInfo) {
        guard event.id == id else { return }
        self.event = event
        revision += 1
        error = nil
    }

    func perform(_ action: EventMutation) async throws {
        guard !busy else { throw CancellationError() }
        sending = action
        defer { sending = nil }
        let result = try await client.changeEvent(id, action, key: UUID().uuidString)
        if let result {
            replace(with: result)
        } else {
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

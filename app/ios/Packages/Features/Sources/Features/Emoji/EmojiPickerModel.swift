import Accessibility
import Domain
import Foundation
import Observation

/// One button of the row of categories.
nonisolated enum EmojiCategory: Hashable, Sendable {
    case frequent, server
    /// A group of Unicode, by its identifier.
    case group(String)

    var symbol: String {
        switch self {
        case .frequent: "clock"
        case .server: "sparkles"
        case .group("smileys-emotion"): "face.smiling"
        case .group("people-body"): "hand.wave"
        case .group("animals-nature"): "leaf"
        case .group("food-drink"): "fork.knife"
        case .group("travel-places"): "car"
        case .group("activities"): "soccerball"
        case .group("objects"): "lightbulb"
        case .group("symbols"): "heart"
        case .group: "flag"
        }
    }

    var title: String {
        switch self {
        case .frequent: String(localized: "Frequently Used")
        case .server: String(localized: "Server Emoji")
        case .group("smileys-emotion"): String(localized: "Smileys & Emotion")
        case .group("people-body"): String(localized: "People & Body")
        case .group("animals-nature"): String(localized: "Animals & Nature")
        case .group("food-drink"): String(localized: "Food & Drink")
        case .group("travel-places"): String(localized: "Travel & Places")
        case .group("activities"): String(localized: "Activities")
        case .group("objects"): String(localized: "Objects")
        case .group("symbols"): String(localized: "Symbols")
        case .group: String(localized: "Flags")
        }
    }
}

nonisolated struct EmojiSection: Sendable {
    let category: EmojiCategory
    let title: String
    let refs: [EmojiRef]
    /// Whether it stands for emoji that could not be loaded.
    var failed = false
}

/// What the grid holds: all sections, or the one of the results of a search.
nonisolated struct EmojiPage: Sendable {
    var sections: [EmojiSection] = []
    var isSearch = false
    /// Grows with each page, so that two are compared without their emoji.
    var serial = 0

    /// The first section stands under the line above the grid, which names it.
    var shelves: [EmojiGridPlan.Shelf] {
        sections.indices.map { .init(count: sections[$0].refs.count, titled: $0 > 0) }
    }

    /// Where a section of another page is in this one.
    func place(of section: EmojiSection) -> Int? {
        sections.firstIndex { $0.category == section.category && $0.title == section.title }
    }
}

/// All that a cell shows.
nonisolated struct EmojiFace: Equatable, Sendable {
    /// Nil while the server's emoji are loading, or when the server gives no picture.
    var picture: EmojiPicture?
    var label: String
    var identifier: String
}

/// What one open picker shows. What a cell, the row of categories and the grid need is apart, so that a scroll draws
/// only the row and a choice of tone only the cells.
@MainActor @Observable
final class EmojiPickerModel {
    struct Jump: Equatable {
        let category: EmojiCategory
        let serial: Int
    }

    private let catalog: EmojiCatalog
    private(set) var page = EmojiPage()
    /// The buttons of the row, which stay while the grid holds results.
    private(set) var categories: [EmojiCategory] = []
    private(set) var current = EmojiCategory.frequent
    /// The name of the section at the top of the grid.
    private(set) var heading = ""
    private(set) var jump: Jump?
    var tone = EmojiTone.none
    var query = "" {
        didSet { if oldValue != query { search() } }
    }
    @ObservationIgnored private var library: EmojiLibrary?
    @ObservationIgnored private var book = ServerEmojiBook.empty
    @ObservationIgnored private var frequent: [String] = []
    /// Whether the server's emoji are here, or failed.
    @ObservationIgnored private var settled = false
    @ObservationIgnored private var failed = false
    @ObservationIgnored private var searching: Task<Void, Never>?
    @ObservationIgnored private let announce: (Int) -> Void

    init(
        catalog: EmojiCatalog,
        announce: @escaping (Int) -> Void = {
            AccessibilityNotification.Announcement(String(localized: "\($0) results")).post()
        }
    ) {
        self.catalog = catalog
        self.announce = announce
    }

    /// Shows what is here at once and the server's emoji when they come. The frequently used ones keep the order that
    /// they have now.
    func open(from source: any ServerEmojiSource, library: Task<EmojiLibrary?, Never> = EmojiLibrary.shared) async {
        if frequent.isEmpty { frequent = catalog.frequent.values() }
        self.library = await library.value
        if catalog.loaded { take() }
        compose()
        await load(from: source)
    }

    func load(from source: any ServerEmojiSource) async {
        // The list that this picker shows does not change under the finger.
        guard !settled || failed else { return }
        await catalog.load(from: source)
        guard !Task.isCancelled else { return }
        take()
        compose()
    }

    private func take() {
        book = catalog.book
        failed = catalog.failed
        settled = true
    }

    // MARK: Pages

    private func compose() {
        var sections = [EmojiSection(category: .frequent, title: EmojiCategory.frequent.title, refs: frequentRefs)]
        let server = EmojiCategory.server
        if failed {
            sections.append(EmojiSection(category: server, title: server.title, refs: [], failed: true))
        } else {
            sections += book.sections.map {
                EmojiSection(category: server, title: $0.category ?? server.title, refs: $0.refs)
            }
        }
        sections += (library?.groups ?? []).map {
            EmojiSection(category: .group($0.id), title: EmojiCategory.group($0.id).title, refs: $0.refs)
        }
        all = sections
        let categories = sections.reduce(into: [EmojiCategory]()) { row, section in
            if row.last != section.category { row.append(section.category) }
        }
        if self.categories != categories { self.categories = categories }
        if page.isSearch || !EmojiIndex.query(query).isEmpty { search() } else { show(sections, isSearch: false) }
    }

    /// The sections of the page without a search.
    @ObservationIgnored private var all: [EmojiSection] = []

    private var frequentRefs: [EmojiRef] {
        let chosen = refs(of: frequent)
        let usual = refs(of: FrequentEmoji.usual).filter { !chosen.contains($0) }
        return chosen + usual.prefix(max(0, FrequentEmoji.usual.count - chosen.count))
    }

    private func refs(of values: [String]) -> [EmojiRef] {
        values.compactMap { value in
            guard value.hasPrefix(":") else { return library?.place(of: value).map(EmojiRef.unicode) }
            return book.place(of: value).map(EmojiRef.server) ?? (settled ? nil : .awaited(value))
        }
    }

    private func show(_ sections: [EmojiSection], isSearch: Bool) {
        page = EmojiPage(sections: sections, isSearch: isSearch, serial: page.serial + 1)
        if !isSearch, heading.isEmpty { heading = sections.first?.title ?? "" }
    }

    // MARK: Search

    private func search() {
        searching?.cancel()
        let query = EmojiIndex.query(query)
        guard !query.isEmpty else {
            if page.isSearch {
                show(all, isSearch: false)
                see(section: 0)
            }
            return
        }
        searching = Task { [library, book, announce] in
            let refs = await Self.results(for: query, in: library, and: book)
            guard !Task.isCancelled else { return }
            show([EmojiSection(category: .frequent, title: "", refs: refs)], isSearch: true)
            // Spoken when the typing rests, not at each letter.
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { announce(refs.count) }
        }
    }

    @concurrent nonisolated static func results(
        for query: String, in library: EmojiLibrary?, and book: ServerEmojiBook
    ) async -> [EmojiRef] {
        guard !Task.isCancelled else { return [] }
        let server = book.index.matches(query)
        let unicode = library?.index.matches(query) ?? [:]
        return EmojiIndex.Rank.allCases.flatMap { rank in
            (server[rank] ?? []).map(EmojiRef.server) + (unicode[rank] ?? []).map(EmojiRef.unicode)
        }
    }

    // MARK: Categories

    func go(to category: EmojiCategory) {
        guard !page.isSearch else { return }
        jump = Jump(category: category, serial: (jump?.serial ?? 0) + 1)
        current = category
    }

    /// Tells which section is in view: `top` at the upper edge, and `section` as the one to mark in the row.
    func see(section: Int, top: Int? = nil) {
        guard !page.isSearch, page.sections.indices.contains(section) else { return }
        let category = page.sections[section].category
        if current != category { current = category }
        name(top: top ?? section)
    }

    /// Names the section at the upper edge and leaves the mark where a tap put it.
    func name(top: Int) {
        guard !page.isSearch, page.sections.indices.contains(top) else { return }
        let title = page.sections[top].title
        if heading != title { heading = title }
    }

    // MARK: Emoji

    func face(_ ref: EmojiRef, in section: EmojiSection, tone: EmojiTone) -> EmojiFace {
        let frequent = section.category == .frequent && !page.isSearch
        switch ref {
        case .unicode(let place):
            guard let emoji = library?.emoji[place] else { return EmojiFace(label: "", identifier: "") }
            return EmojiFace(
                picture: .glyph(emoji[tone]), label: emoji.name,
                identifier: (frequent ? "quick-reaction-" : "emoji-") + emoji.glyph)
        case .server(let place):
            let item = book.items[place]
            return EmojiFace(
                picture: (item.staticImage ?? item.image).map(EmojiPicture.still), label: item.code,
                identifier: (frequent ? "quick-reaction-" : "emoji-") + item.code)
        case .awaited(let code):
            return EmojiFace(label: code, identifier: "quick-reaction-" + code)
        }
    }

    /// The six forms of an emoji that has tones, or none.
    func tones(of ref: EmojiRef) -> [(tone: EmojiTone, glyph: String)] {
        guard case .unicode(let place) = ref, let emoji = library?.emoji[place], !emoji.tones.isEmpty else { return [] }
        return EmojiTone.allCases.map { ($0, emoji[$0]) }
    }

    /// Counts the emoji as used and gives what to insert, or nil for one that is not here yet.
    func choose(_ ref: EmojiRef, tone: EmojiTone? = nil) -> String? {
        switch ref {
        case .unicode(let place):
            guard let emoji = library?.emoji[place] else { return nil }
            catalog.frequent.add(emoji.glyph)
            return emoji[tone ?? self.tone]
        case .server(let place):
            catalog.frequent.add(book.items[place].code)
            return book.items[place].code
        case .awaited:
            return nil
        }
    }
}

import Domain
import Foundation
import Observation

/// The emoji of one server, in sections and with an index of their own.
nonisolated struct ServerEmojiBook: Sendable {
    struct Section: Sendable {
        /// Nil for those without a category.
        let category: String?
        let refs: [EmojiRef]
    }

    let items: [ComposerEmoji]
    let sections: [Section]
    let index: EmojiIndex
    private let places: [String: Int]

    static let empty = ServerEmojiBook([])

    init(_ items: [ComposerEmoji]) {
        self.items = items
        places = Dictionary(items.indices.map { (items[$0].code, $0) }, uniquingKeysWith: { first, _ in first })
        let named = Dictionary(grouping: items.indices) { items[$0].category ?? "" }
        sections = named.keys
            .sorted { $0.isEmpty != $1.isEmpty ? $0.isEmpty : $0.localizedStandardCompare($1) == .orderedAscending }
            .map { Section(category: $0.isEmpty ? nil : $0, refs: (named[$0] ?? []).map(EmojiRef.server)) }
        index = EmojiIndex(items.map { EmojiIndex.Entry(names: [$0.shortcode], keywords: $0.aliases) })
    }

    func place(of code: String) -> Int? { places[code] }

    @concurrent static func make(_ items: [ComposerEmoji]) async -> ServerEmojiBook { ServerEmojiBook(items) }
}

/// The server's emoji and those used most, for one account. Its pickers, its composer and its voice rooms share one.
@MainActor @Observable
final class EmojiCatalog {
    private(set) var book = ServerEmojiBook.empty
    /// Whether the server answered.
    private(set) var loaded = false
    /// Whether it did not, and there is nothing from before.
    private(set) var failed = false
    let frequent: FrequentEmoji
    @ObservationIgnored private var loadedAt: Date?
    @ObservationIgnored private var loading: Task<Void, Never>?
    /// How long the server's list counts as current.
    private static let lifetime: TimeInterval = 10 * 60

    init(frequent: FrequentEmoji = FrequentEmoji(key: nil)) { self.frequent = frequent }

    /// Asks the server unless its list is current. What was loaded before stays in use meanwhile.
    func load(from source: any ServerEmojiSource, now: Date = .now) async {
        if let loadedAt, now.timeIntervalSince(loadedAt) < Self.lifetime { return }
        // One request serves all that wait, and goes on when the first of them leaves.
        let task =
            loading
            ?? Task {
                defer { loading = nil }
                do {
                    book = await ServerEmojiBook.make(try await source.composerEmojis())
                    loadedAt = now
                    loaded = true
                    failed = false
                } catch {
                    failed = !loaded
                }
            }
        loading = task
        await task.value
    }

    subscript(code: String) -> CustomEmoji? { book.place(of: code).flatMap { book.items[$0].custom } }
}

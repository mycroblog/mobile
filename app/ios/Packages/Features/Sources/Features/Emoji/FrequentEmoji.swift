import Foundation

/// How often emoji were chosen, where a choice counts less the older it is.
nonisolated struct EmojiUses: Codable, Equatable, Sendable {
    struct Use: Codable, Equatable, Sendable {
        /// The count at `at`.
        var count: Double
        var at: Date

        func count(at now: Date) -> Double {
            count * exp2(-max(0, now.timeIntervalSince(at)) / EmojiUses.halfLife)
        }
    }

    /// The time in which a choice loses half of its weight.
    static let halfLife: TimeInterval = 14 * 24 * 60 * 60
    /// How many are remembered: more than are shown, so that a new one can rise.
    static let limit = 100
    static let shown = 32

    private(set) var uses: [String: Use] = [:]

    mutating func add(_ value: String, at now: Date) {
        uses[value] = Use(count: (uses[value]?.count(at: now) ?? 0) + 1, at: now)
        // The one just chosen stays, however little it counts yet.
        if uses.count > Self.limit, let last = ranked(at: now).last(where: { $0 != value }) { uses[last] = nil }
    }

    /// The emoji that count most first, and of equal ones the newer.
    func ranked(at now: Date) -> [String] {
        uses.map { (value: $0.key, count: $0.value.count(at: now), at: $0.value.at) }
            .sorted { ($0.count, $0.at, $1.value) > ($1.count, $1.at, $0.value) }
            .map(\.value)
    }
}

/// The frequently used emoji of one account, kept on this device.
@MainActor final class FrequentEmoji {
    /// What is offered until something was chosen.
    nonisolated static let usual = ["👍", "❤️", "😂", "🎉", "🙏", "🔥", "🥰", "😭"]

    private let defaults: UserDefaults
    private let key: String?
    private var uses: EmojiUses

    /// - Parameter key: The key of the account's context, or nil to keep nothing.
    init(key: String?, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.key = key.map { "emoji.frequent." + $0 }
        uses =
            self.key.flatMap { defaults.data(forKey: $0) }
            .flatMap { try? JSONDecoder().decode(EmojiUses.self, from: $0) } ?? EmojiUses()
    }

    /// Emoji of Unicode without their tone, and codes of the server's, in the order of the picker.
    func values(now: Date = .now) -> [String] {
        let ranked = uses.ranked(at: now)
        return ranked.isEmpty ? Self.usual : Array(ranked.prefix(EmojiUses.shown))
    }

    func add(_ value: String, now: Date = .now) {
        uses.add(value, at: now)
        guard let key, let data = try? JSONEncoder().encode(uses) else { return }
        defaults.set(data, forKey: key)
    }

    func forget() {
        uses = EmojiUses()
        if let key { defaults.removeObject(forKey: key) }
    }
}

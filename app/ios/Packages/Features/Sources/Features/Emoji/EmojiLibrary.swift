import Foundation

/// The tone of the skin that people and hands are shown in.
nonisolated enum EmojiTone: Int, CaseIterable, Sendable {
    case none, light, mediumLight, medium, mediumDark, dark

    /// Where the device keeps the choice.
    static let key = "emoji.tone"
}

/// One emoji of Unicode, with the names that `shared/emoji/emoji.json` gives it.
nonisolated struct UnicodeEmoji: Sendable {
    let glyph: String
    /// The five tones from light to dark, or none.
    let tones: [String]
    /// Its name in the language of the app.
    let name: String

    subscript(tone: EmojiTone) -> String {
        tones.indices.contains(tone.rawValue - 1) ? tones[tone.rawValue - 1] : glyph
    }
}

/// Which emoji a place of the picker holds: small, so that thousands of them cost nothing to pass around.
nonisolated enum EmojiRef: Hashable, Sendable {
    /// Its place in ``EmojiLibrary/emoji``.
    case unicode(Int)
    /// Its place in ``ServerEmojiBook/items``.
    case server(Int)
    /// The code of an emoji of the server that was used before, while the server's are loading.
    case awaited(String)
}

/// Every emoji of Unicode by group, and the index that finds them. Read once in the life of the app.
nonisolated final class EmojiLibrary: Sendable {
    struct Group: Sendable {
        /// The identifier that Unicode gives the group, such as `smileys-emotion`.
        let id: String
        let refs: [EmojiRef]
    }

    let emoji: [UnicodeEmoji]
    let groups: [Group]
    let index: EmojiIndex
    private let places: [String: Int]

    init(json: Data, japanese: Bool) throws {
        struct Item: Decodable {
            let e: String
            let t: [String]?
            let en: [String]
            let ja: [String]
        }
        struct List: Decodable {
            let id: String
            let emoji: [Item]
        }
        struct File: Decodable { let groups: [List] }

        var emoji: [UnicodeEmoji] = []
        var groups: [Group] = []
        var entries: [EmojiIndex.Entry] = []
        var places: [String: Int] = [:]
        for list in try JSONDecoder().decode(File.self, from: json).groups {
            let first = emoji.count
            for item in list.emoji {
                let words = japanese ? [item.ja, item.en] : [item.en, item.ja]
                for glyph in [item.e] + (item.t ?? []) { places[glyph] = emoji.count }
                emoji.append(UnicodeEmoji(glyph: item.e, tones: item.t ?? [], name: words[0].first ?? item.e))
                entries.append(
                    EmojiIndex.Entry(
                        names: [item.e] + words.compactMap(\.first),
                        keywords: words.flatMap { $0.dropFirst() }.flatMap {
                            $0.split(separator: "|").map(String.init)
                        }))
            }
            groups.append(Group(id: list.id, refs: (first..<emoji.count).map(EmojiRef.unicode)))
        }
        self.emoji = emoji
        self.groups = groups
        self.places = places
        index = EmojiIndex(entries)
    }

    /// The place of an emoji, given in any of its tones.
    func place(of glyph: String) -> Int? { places[glyph] }

    /// The library of the app, or nil when its file is missing. Asking for it the first time reads it.
    static let shared = Task.detached(priority: .userInitiated) { () -> EmojiLibrary? in
        guard let file = Bundle.main.url(forResource: "emoji", withExtension: "json"),
            let json = try? Data(contentsOf: file)
        else { return nil }
        let japanese = Bundle.main.preferredLocalizations.first?.hasPrefix("ja") == true
        return try? EmojiLibrary(json: json, japanese: japanese)
    }
}

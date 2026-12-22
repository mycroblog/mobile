import Foundation

/// The names and keywords of many emoji in one run of bytes, folded once, so that a search is one scan of memory.
///
/// Each entry is its mark, its names and its keywords, each piece behind a mark of its kind. What stands around a match
/// thus tells whether it is a whole name, its beginning, the beginning of a keyword or something inside.
nonisolated struct EmojiIndex: Sendable {
    struct Entry: Sendable {
        var names: [String]
        var keywords: [String]
    }

    /// How well an entry matches, the best first.
    enum Rank: Int, CaseIterable, Sendable {
        case name, beginningOfName, beginningOfKeyword, inside
    }

    private enum Mark {
        static let name: UInt8 = 1
        static let keyword: UInt8 = 2
        static let entry: UInt8 = 3
    }

    private let bytes: [UInt8]
    /// Where each entry starts, in the order of the entries.
    private let starts: [Int]

    init(_ entries: [Entry]) {
        var text = ""
        for entry in entries {
            text.unicodeScalars.append(Unicode.Scalar(Mark.entry))
            for (mark, pieces) in [(Mark.name, entry.names), (Mark.keyword, entry.keywords)] {
                for piece in pieces {
                    text.unicodeScalars.append(Unicode.Scalar(mark))
                    text += piece
                }
            }
        }
        text.unicodeScalars.append(Unicode.Scalar(Mark.entry))
        let bytes = Array(Self.fold(text).utf8)
        self.bytes = bytes
        starts = Array(bytes.indices.filter { bytes[$0] == Mark.entry }.dropLast())
    }

    /// The places of the entries that hold `query`, which is folded, by rank and then in their own order.
    func matches(_ query: String) -> [Rank: [Int]] {
        let query = Array(query.utf8)
        guard !query.isEmpty, !starts.isEmpty else { return [:] }
        var found: [Rank: [Int]] = [:]
        var entry = 0
        var best: Rank?
        bytes.withUnsafeBytes { all in
            guard let base = all.baseAddress else { return }
            var place = 0
            while place < all.count, let hit = memmem(base + place, all.count - place, query, query.count) {
                let start = UnsafeRawPointer(hit) - base
                if entry + 1 < starts.count, starts[entry + 1] <= start {
                    if let best { found[best, default: []].append(entry) }
                    best = nil
                    entry = last(notAfter: start, from: entry + 1)
                }
                let rank: Rank =
                    switch (all[start - 1], all[start + query.count]) {
                    case (Mark.name, ...Mark.entry): .name
                    case (Mark.name, _): .beginningOfName
                    case (Mark.keyword, _): .beginningOfKeyword
                    default: .inside
                    }
                if rank.rawValue < best?.rawValue ?? .max { best = rank }
                // Nothing in this entry can be better than its name.
                place = rank == .name ? (entry + 1 < starts.count ? starts[entry + 1] : all.count) : start + 1
            }
        }
        if let best { found[best, default: []].append(entry) }
        return found
    }

    /// The last entry that starts at `limit` or before.
    private func last(notAfter limit: Int, from: Int) -> Int {
        var low = from
        var high = starts.count - 1
        while low < high {
            let middle = (low + high + 1) / 2
            if starts[middle] <= limit { low = middle } else { high = middle - 1 }
        }
        return low
    }

    /// `text` without the differences that a search passes over: width and other compatibility forms, case, katakana
    /// and hiragana, the tone of an emoji and whether it asks for its picture.
    static func fold(_ text: String) -> String {
        var folded = String.UnicodeScalarView()
        for scalar in text.precomposedStringWithCompatibilityMapping.lowercased().unicodeScalars {
            switch scalar.value {
            case 0x30A1...0x30F6, 0x30FD...0x30FE:
                if let hiragana = Unicode.Scalar(scalar.value - 0x60) { folded.append(hiragana) }
            case 0xFE0E, 0xFE0F, 0x1F3FB...0x1F3FF: break
            default: folded.append(scalar)
            }
        }
        return String(folded)
    }

    /// What the reader typed, ready for `matches`. The colons around a shortcode are not part of its name.
    static func query(_ text: String) -> String {
        let ends = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ":"))
        // The marks cannot be typed, but they can be pasted.
        let typed = fold(text).unicodeScalars.filter { $0.value > UInt32(Mark.entry) }
        return String(String.UnicodeScalarView(typed)).trimmingCharacters(in: ends)
    }
}

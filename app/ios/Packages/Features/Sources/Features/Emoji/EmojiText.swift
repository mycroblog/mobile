import Domain
import SwiftUI

/// Finds the emoji in a text: those that are drawn in ``EmojiFont``. Text without any costs one look at its bytes.
nonisolated enum EmojiRuns {
    /// The emoji of `text`, with neighbours in one range.
    static func ranges(in text: String) -> [Range<String.Index>] {
        guard mayHoldEmoji(text) else { return [] }
        let key = text as NSString
        if let kept = kept.object(forKey: key) { return kept.ranges(in: text) }
        let found = Found(ranges: scan(text), in: text)
        kept.setObject(found, forKey: key, cost: text.utf8.count)
        return found.ranges(in: text)
    }

    /// Whether `text` has bytes that an emoji may start with. Letters, kana and kanji pass without a closer look.
    static func mayHoldEmoji(_ text: String) -> Bool {
        var before: UInt8 = 0
        for byte in text.utf8 {
            switch (before, byte) {
            // From U+1F000; the arrows and signs from U+2300 to U+2BFF, and a keycap; FE0F, which asks for a picture.
            case (0xF0, 0x9F), (0xE2, 0x83), (0xE2, 0x8C...0xAF), (0xEF, 0xB8): return true
            default: before = byte
            }
        }
        return false
    }

    static func scan(_ text: String) -> [Range<String.Index>] {
        var ranges: [Range<String.Index>] = []
        var place = text.startIndex
        while place < text.endIndex {
            let next = text.index(after: place)
            if isEmoji(text[place]) {
                if let last = ranges.last, last.upperBound == place {
                    ranges[ranges.count - 1] = last.lowerBound..<next
                } else {
                    ranges.append(place..<next)
                }
            }
            place = next
        }
        return ranges
    }

    /// Whether a character is drawn as a picture: by itself, or as FE0F, a joiner, a tone or a keycap ask for it. A
    /// digit, `#`, `©` or `❤` alone is text.
    static func isEmoji(_ character: Character) -> Bool {
        let scalars = character.unicodeScalars
        guard let first = scalars.first else { return false }
        // The font knows emoji that the Unicode tables of the system may not know yet.
        let isNew =
            (0x1F000...0x1FAFF).contains(first.value) && first.properties.generalCategory == .unassigned
        guard first.properties.isEmoji || isNew else { return false }
        let rest = scalars.dropFirst()
        // FE0E asks for text.
        if rest.first?.value == 0xFE0E { return false }
        return isNew || first.properties.isEmojiPresentation
            || rest.contains {
                $0.value == 0xFE0F || $0.value == 0x20E3 || $0.value == 0x200D || $0.properties.isEmojiModifier
            }
    }

    /// The ranges by their offsets, as a copy of the text has other indices.
    private final class Found: Sendable {
        let offsets: [Range<Int>]

        init(ranges: [Range<String.Index>], in text: String) {
            offsets = ranges.map { $0.lowerBound.utf16Offset(in: text)..<$0.upperBound.utf16Offset(in: text) }
        }

        func ranges(in text: String) -> [Range<String.Index>] {
            offsets.map {
                String.Index(utf16Offset: $0.lowerBound, in: text)..<String.Index(utf16Offset: $0.upperBound, in: text)
            }
        }
    }

    /// The last texts with emoji: a timeline draws the same ones again and again.
    private nonisolated(unsafe) static let kept = {
        let cache = NSCache<NSString, Found>()
        cache.totalCostLimit = 512 * 1024
        return cache
    }()
}

extension AttributedString {
    /// Sets `font` on the emoji among its characters.
    nonisolated mutating func draw(emojiIn font: Font) {
        let text = String(characters)
        let scalars = text.unicodeScalars
        // Both have the same scalars, though their indices differ. Setting a font moves no index's place in the text.
        var seen = (text.startIndex, 0)
        for range in EmojiRuns.ranges(in: text) {
            let first = seen.1 + scalars.distance(from: seen.0, to: range.lowerBound)
            let end = first + scalars.distance(from: range.lowerBound, to: range.upperBound)
            seen = (range.upperBound, end)
            let start = index(startIndex, offsetByUnicodeScalars: first)
            self[start..<index(start, offsetByUnicodeScalars: end - first)].swiftUI.font = font
        }
    }
}

/// Gives `content` the font of emoji at the size of the text around it, whose lines thus keep their height. For texts
/// with emoji only: another text has no use for the font.
struct WithEmojiFont<Content: View>: View {
    @ViewBuilder let content: (Font) -> Content
    @Environment(\.font) private var font
    @Environment(\.fontResolutionContext) private var context

    var body: some View {
        content(.custom(EmojiFont.name, fixedSize: (font ?? .body).resolve(in: context).pointSize))
    }
}

/// A text that people wrote, with its emoji drawn as everywhere in the app.
struct EmojiText: View {
    private let text: AttributedString
    private let hasEmoji: Bool
    private let around: (Text) -> Text

    /// - Parameter around: Puts the text into a sentence.
    init(_ text: String, around: @escaping (Text) -> Text = { $0 }) {
        self.text = AttributedString(text)
        hasEmoji = !EmojiRuns.ranges(in: text).isEmpty
        self.around = around
    }

    init(_ text: AttributedString) {
        self.text = text
        hasEmoji = !EmojiRuns.ranges(in: String(text.characters)).isEmpty
        around = { $0 }
    }

    var body: some View {
        if hasEmoji {
            WithEmojiFont { font in
                around(Text(drawn(in: font)))
            }
        } else {
            around(Text(text))
        }
    }

    private func drawn(in font: Font) -> AttributedString {
        var text = text
        text.draw(emojiIn: font)
        return text
    }
}

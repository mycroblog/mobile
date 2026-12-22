import Domain
import Foundation
import SwiftUI
import Testing

@testable import Features

@MainActor struct EmojiTextTests {
    private func emoji(in text: String) -> [String] { EmojiRuns.ranges(in: text).map { String(text[$0]) } }

    @Test(arguments: [
        ("今日は😀いい天気☀️", ["😀", "☀️"]), ("👍🏽👨‍👩‍👧🇯🇵", ["👍🏽👨‍👩‍👧🇯🇵"]), ("1️⃣ #️⃣ 2", ["1️⃣", "#️⃣"]),
        ("🏴󠁧󠁢󠁥󠁮󠁧󠁿 ok", ["🏴󠁧󠁢󠁥󠁮󠁧󠁿"]), ("❤️‍🔥", ["❤️‍🔥"]), ("⭐ and ㊗️", ["⭐", "㊗️"]), ("☝🏽", ["☝🏽"]),
    ])
    func emojiAreFoundWithAllTheirParts(text: String, emoji: [String]) {
        #expect(self.emoji(in: text) == emoji)
        // Again, from what was kept.
        #expect(self.emoji(in: text) == emoji)
    }

    @Test(arguments: ["", "0123 #tag *", "© ™ ❤ ☀", "カタカナと漢字、ひらがな。", "→ — “quoted” …", "😀\u{FE0E}", "№ ㊗"])
    func textStaysText(text: String) { #expect(emoji(in: text).isEmpty) }

    @Test func ordinaryTextIsNotLookedAtTwice() {
        for text in ["Hello, world — “it’s” fine…", "吾輩は猫である。名前はまだ無い。", "한국어 العربية"] {
            #expect(!EmojiRuns.mayHoldEmoji(text))
        }
    }

    @Test func everyEmojiOfThePickerIsFound() throws {
        for emoji in try EmojiPickerTests.library().emoji {
            for glyph in [emoji.glyph] + emoji.tones { #expect(self.emoji(in: "a\(glyph)b") == [glyph]) }
        }
    }

    @Test func onlyTheEmojiGetTheFontAndLinksStay() throws {
        var text = AttributedString("猫 😀 a")
        text.link = URL(string: "https://example.org")
        text.draw(emojiIn: .custom(EmojiFont.name, fixedSize: 17))
        let runs = text.runs.map { (String(text[$0.range].characters), $0.swiftUI.font != nil) }
        #expect(runs.map(\.0) == ["猫 ", "😀", " a"])
        #expect(runs.map(\.1) == [false, true, false])
        #expect(text.runs.allSatisfy { $0.link != nil })
    }

    @Test func aLongTimelineCostsLittle() {
        let plain = String(repeating: "今日はとてもいい天気なので散歩に出かけました。", count: 20)
        let mixed = plain + "🎉👍🏽"
        let clock = ContinuousClock()
        let scan = clock.measure { for _ in 0..<1000 { _ = EmojiRuns.ranges(in: plain) } }
        let kept = clock.measure { for _ in 0..<1000 { _ = EmojiRuns.ranges(in: mixed) } }
        print("emoji: a text of \(plain.count) characters without emoji \(scan / 1000), with some \(kept / 1000)")
        #expect(scan < .seconds(5))
        #expect(kept < .seconds(5))
    }
}

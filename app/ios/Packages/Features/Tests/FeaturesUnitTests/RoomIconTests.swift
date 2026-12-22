import Domain
import Testing

@testable import Features

@MainActor struct RoomIconTests {
    @Test func anEmojiOfTheServerIsKeptAsTheServerNamesIt() {
        var options = RoomOptions()
        options.choose(icon: ":cat_2:")
        #expect(options.icon == "cat_2")
        #expect(options.iconCode == ":cat_2:")
    }

    @Test func aUnicodeEmojiStaysAsItIs() {
        var options = RoomOptions()
        #expect(options.iconCode.isEmpty)
        for emoji in ["🎧", "❤️", "👍🏽"] {
            options.choose(icon: emoji)
            #expect(options.icon == emoji)
            #expect(options.iconCode == emoji)
        }
    }
}

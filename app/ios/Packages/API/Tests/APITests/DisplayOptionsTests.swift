import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct DisplayOptionsTests {
    let origin = URL(string: "https://example.org")!

    @Test func interactionRulesRoundTripAndFiltersKeepUndeterminedLanguages() async throws {
        let body = Data(
            """
            {"locale":"ja","locale_follows_browser":false,"time_zone":"Asia/Tokyo","time_zone_chosen":true,
            "time_zone_follows_browser":false,"default_visibility":"private","default_post_language":"und",
            "default_interaction_policy":{"reply":{"automatic":"mentioned","manual":"followers"},
            "announce":{"automatic":"nobody"},"quote":{"automatic":"everyone"}},
            "require_media_description":true,"timeline_auto_insert":false,"link_card_size":"small",
            "timeline_languages":["ja"]}
            """.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let preferences = try await client.preferences()
        let display = preferences.display
        #expect(display.language == "ja")
        #expect(display.zone == "Asia/Tokyo")
        #expect(display.smallCards && !display.autoInsert)
        #expect(display.accepts("und"))
        #expect(display.accepts(""))
        #expect(display.accepts("JA"))
        #expect(!display.accepts("en"))
        #expect(preferences.rules[.reply] == PostRule(automatic: .mentioned, manual: .followers))
        #expect(preferences.rules[.announce] == PostRule(automatic: .nobody))
        let updated = try await client.update(.rule(.reply, PostRule(automatic: .mentioned, manual: .followers)))
        #expect(updated == preferences)
        #expect(transport.sent.last?.operationID == "updatePreferences")
    }

    @Test func emojiQuotaAndNamesAreEnforcedBeforeUpload() async throws {
        #expect(EmojiSubmission(shortcode: "a") == nil)
        #expect(EmojiSubmission(shortcode: "a-3") == nil)
        #expect(EmojiSubmission(shortcode: "A_3") != nil)
        #expect(EmojiSubmission(shortcode: "", replacing: "one") != nil)
        let body = Data(
            """
            {"items":[],"used":2,"pending":1,"limit":2,"resets_at":"2027-01-01T00:00:00Z"}
            """.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let answer = try await client.ownEmojis(cursor: nil)
        #expect(answer.page.items.isEmpty)
        #expect(answer.quota.used == 2 && answer.quota.pending == 1)
        #expect(!answer.quota.allowsRequest)
    }
}

import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct DisplayOptionsTests {
    let origin = URL(string: "https://example.org")!

    @Test func interactionChoicesRoundTripAndFiltersKeepUndeterminedLanguages() async throws {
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
        let page = try await client.page(.publishing, cursor: nil)
        let display = try #require(page.options)
        #expect(display.language == "ja")
        #expect(display.zone == "Asia/Tokyo")
        #expect(display.smallCards && !display.autoInsert)
        #expect(display.accepts("und"))
        #expect(display.accepts(""))
        #expect(display.accepts("JA"))
        #expect(!display.accepts("en"))
        let reply = try #require(page.items.first { $0.target == "reply" })
        #expect(reply.choices.contains(reply.detail))
        #expect(!reply.choices.contains("everyone · approve followers"))
        try await client.apply(.publishing, target: reply.target, action: .choose, input: reply.detail)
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
        let page = try await client.page(.emojis, cursor: nil)
        #expect(page.items.count == 1)
        #expect(!page.items.contains { $0.buttons.contains(.requestEmoji) })
    }

    @Test func publicCostsUseCalendarYearsAndKeepCurrencyAndEstimates() async throws {
        let body = Data(
            """
            {"granularity":"month","basis":"amortized","periods":[{"label":"2025-12",
             "starts_on":"2025-12-01","ends_on":"2025-12-31","estimated":true,
             "totals":[{"amount":"1.20","currency":"USD"}],
             "breakdown":[{"category":"other","provider":"example","amount":{"amount":"1.20","currency":"USD"}}],
             "converted":{"amount":{"amount":"180","currency":"JPY"},"unconverted":[]}}],
             "rules":{"week_start":"monday","sources":[]}}
            """.utf8)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: body)
        let client = APIClient(origin: origin, transport: transport)
        let page = try await client.page(.costs, cursor: "2025")
        let row = try #require(page.items.first)
        #expect(row.title.contains("Estimated"))
        #expect(row.detail.contains("1.20 USD"))
        #expect(row.detail.contains("180 JPY"))
        #expect(row.detail.contains("example"))
        #expect(page.cursor == "2024")
        #expect(transport.sent.first?.request.path?.contains("from=2025-01-01") == true)
    }
}

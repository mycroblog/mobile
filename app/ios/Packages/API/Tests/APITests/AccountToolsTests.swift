import API
import Domain
import Foundation
import HTTPTypes
import Testing

/// The settings of an account arrive as values: no state, date or amount is a text the screen would have to read.
struct AccountToolsTests {
    private func client(_ json: String, status: HTTPResponse.Status = .ok) -> APIClient {
        let type = status == .ok ? "application/json" : "application/problem+json"
        return APIClient(
            origin: URL(string: "https://example.org")!,
            transport: StubTransport(status: status, contentType: type, body: Data(json.utf8)))
    }

    @Test func aSubscriptionKeepsItsStatePriceAndDates() async throws {
        let status = try await client(
            """
            {"subscription":{"id":"1","state":"past_due","plan_id":"2","plan_name":"Gold","plan_rank":1,"role_id":"3",
            "interval":"month","price":{"amount":"4.50","currency":"USD"},"started_at":"2026-01-02T03:04:05Z",
            "period_ends_at":"2026-02-02T03:04:05Z","grace_ends_at":"2026-02-09T03:04:05Z",
            "scheduled_change":{"plan_id":"4","plan_name":"Silver","interval":"year",
            "price":{"amount":"3000","currency":"JPY"},"effective_at":"2026-03-02T03:04:05Z"}}}
            """
        ).supporterStatus()

        guard case .member(let membership) = status else {
            Issue.record("no membership in \(status)")
            return
        }
        #expect(membership.state == .pastDue)
        #expect(membership.price == Price(amount: 4.5, currency: "USD"))
        #expect(membership.interval == .month)
        #expect(membership.startedAt == Date(timeIntervalSince1970: 1_767_323_045))
        #expect(membership.graceEndsAt != nil)
        #expect(membership.scheduledChange?.price == Price(amount: 3000, currency: "JPY"))
        #expect(membership.scheduledChange?.interval == .year)
    }

    @Test func withoutASubscriptionTheReasonIsKnown() async throws {
        #expect(
            try await client(#"{"ineligible_reason":"email_unverified"}"#).supporterStatus() == .none(.emailUnverified))
        #expect(try await client("{}").supporterStatus() == .none(nil))
    }

    @Test func aRefusedChangeCarriesTheServersExplanation() async {
        let client = client(
            """
            {"type":"/api/v1/problems/validation","title":"Not valid","status":422,
            "detail":"Mars/Olympus is not a time zone.","field":"time_zone"}
            """, status: .unprocessableContent)

        await #expect(throws: TimelineLoadError.problem(title: "Mars/Olympus is not a time zone.", status: 422)) {
            try await client.update(.timeZone("Mars/Olympus"))
        }
    }

    @Test func anEmojiRequestHasItsImageStateAndReason() async throws {
        let page = try await client(
            """
            {"items":[{"id":"1","kind":"image","state":"rejected","shortcode":"cat","emoji_id":"9",
            "url":"https://example.org/cat.png","static_url":"https://example.org/cat.png","reason":"Too small",
            "created_at":"2026-01-02T03:04:05Z"}],"next_cursor":"more"}
            """
        ).emojiRequests(cursor: nil)

        let request = try #require(page.items.first)
        #expect(request.state == .rejected && request.replacesImage && request.reason == "Too small")
        #expect(request.image?.lastPathComponent == "cat.png")
        #expect(page.cursor == "more")
    }

    @Test func eachKindOfNotificationIsOneRowWithItsChannels() async throws {
        let rows = try await client(
            """
            {"rows":[{"group":"mention","section":"ordinary","types":["mention"],
            "in_app":{"enabled":true,"fixed":false},"email":{"enabled":false,"fixed":false}},
            {"group":"moderation","section":"instance","types":["moderation_notice"],
            "in_app":{"enabled":true,"fixed":true}}]}
            """
        ).notificationDelivery()

        #expect(rows.map(\.kind) == [.mention, .moderation])
        #expect(rows.map(\.kind.topic) == [.posts, .server])
        #expect(rows.first?.email == .init(enabled: false, fixed: false))
        #expect(rows.last?.email == nil && rows.last?.app.fixed == true)
    }

    @Test func automaticDeletionShowsTheRuleTheServerApplies() async throws {
        let rule = """
            "keep_pinned":true,"keep_bookmarked":false,"keep_favourited":false,"keep_media":false,"keep_polls":false,
            "keep_visibilities":["private"],"keep_min_boosts":5,"keep_min_favourites":0
            """
        let policy = try await client(#"{"enabled":true,"min_age_days":30,\#(rule)}"#).retention()
        #expect(policy.days == 30)
        #expect(policy.keeps == [.pinned, .visibility(.private)])
        #expect(policy.keepsBoosts == 5)

        let off = try await client(#"{"enabled":false,"min_age_days":30,\#(rule)}"#).retention()
        #expect(off.days == nil)
    }

    @Test func allowingMoreDropsAnApprovalThatNobodyNeeds() {
        let rule = PostRule(automatic: .nobody, manual: .followers)
        #expect(rule.allowing(.mentioned).manual == .followers)
        #expect(rule.allowing(.followers).manual == nil)
        #expect(rule.allowing(.everyone).manual == nil)
    }
}

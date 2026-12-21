import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct InstanceNavigationTests {
    @Test func aNewDestinationDoesNotBreakDiscoveryOrChangeTheBoundary() async throws {
        var instance = try #require(
            try JSONSerialization.jsonObject(with: SharedFixture.data("instance/response.json")) as? [String: Any])
        var places = try SharedFixture.decode([String: [String]].self, from: "navigation/order.json")
        places["bar"]?.insert("future", at: 1)
        instance["navigation"] = places
        instance["funding_meter"] =
            [
                "visibility": "percent", "label": "2026-12", "starts_on": "2026-12-01", "ends_on": "2026-12-31",
                "percent": 123, "covered": true, "estimated": false, "rail": true,
                "income": ["currency": "USD", "amount": "100"],
            ] as [String: Any]
        let transport = StubTransport(
            status: .ok, contentType: "application/json", body: try JSONSerialization.data(withJSONObject: instance))
        let client = APIClient(origin: URL(string: "https://example.org")!, transport: transport)
        let result = try await client.instance()
        let value = try #require(result.navigation)
        #expect(value.bar == ["events", "voice_rooms", "home", "notifications", "lists", "favourites"])
        #expect(value.menu == places["menu"])
        #expect(value.voiceEnabled)
        #expect(value.funding?.percent == 123)
        #expect(value.funding?.income == nil)
    }
}

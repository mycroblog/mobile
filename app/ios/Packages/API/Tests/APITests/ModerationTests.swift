import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct ModerationTests {
    @Test func historyShowsOnlyPublicReasonsAndChecksTheDeadline() async throws {
        let data = try SharedFixture.data("moderation/actions.json")
        let transport = StubTransport(status: .ok, contentType: "application/json", body: data)
        let page = try await ThreadRequestTests.client(transport).moderation(cursor: "previous")
        let decision = try #require(page.items.first)
        #expect(decision.reason == "Community rules\nCheck the community rules")
        #expect(page.cursor == "more")
        #expect(decision.canAppeal(at: decision.issued))
        #expect(!decision.canAppeal(at: try #require(decision.deadline)))
    }

    @Test func refusedPostAppealsUseTheDecisionIDForBothRequests() async throws {
        let data = try SharedFixture.data("moderation/appeal.json")
        let transport = StubTransport(status: .ok, contentType: "application/json", body: data)
        let client = ThreadRequestTests.client(transport)
        let result = try await client.appealRefusal(
            ThreadRequestTests.id, post: "Original", comment: "Review", key: "key")
        #expect(result.state == "overturned")
        let existing = try await client.hookAppeal(ThreadRequestTests.id)
        #expect(existing.decided != nil)
        #expect(transport.sent.map(\.operationID) == ["appealHookDecision", "getOwnHookAppeal"])
        #expect(transport.sent.allSatisfy { $0.request.path?.contains(ThreadRequestTests.id) == true })
    }
}

import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct PostDetailTests {
    @Test func translationIncludesWarningsPollAndAttribution() async throws {
        let transport = ThreadRequestTests.answer(
            .ok,
            body: """
                {"language":"en","source_language":"ja","content":"<p>A &amp; B</p>","spoiler_text":"Warning",
                 "poll_options":["Tea","Coffee"],"media_attachments":[],"provider":{"name":"Example","id":"name"}}
                """)
        let client = ThreadRequestTests.client(transport)
        let result = try await client.details(ThreadRequestTests.id, request: .translation("en"), cursor: nil)
        let item = try #require(result.entries.first)
        #expect(item.translation == PostTranslation(source: "ja", target: "en", provider: "Example"))
        #expect(item.body == "A & B\nTea\nCoffee")
        #expect(item.warning == "Warning")
        #expect(transport.sent.first?.operationID == "translateStatus")
    }

    @Test func statusChangesUseTheOriginalIDAndFreshStatus() async throws {
        let raw = try SharedFixture.data("thread/status.json")
        var status = try #require(JSONSerialization.jsonObject(with: raw) as? [String: Any])
        status["favourited"] = false
        status["muted"] = true
        status["pinned"] = true
        let response = try JSONSerialization.data(withJSONObject: status)
        let transport = StubTransport(status: .ok, contentType: "application/json", body: response)
        let client = ThreadRequestTests.client(transport)
        let post = Post(id: ThreadRequestTests.id, accountID: "account", createdAt: .now, content: [])
        let actions: [PostAction] = [
            .pin, .unpin, .muteThread, .unmuteThread, .react("👍"), .unreact,
            .policy("announce", PostRule(automatic: .mentioned, manual: .followers)),
        ]
        for action in actions {
            let result = try await client.changePost(post, action: action)
            #expect(result.items.first?.post.actions?.muted == true)
            #expect(result.items.first?.post.actions?.pinned == true)
        }
        #expect(
            transport.sent.map(\.operationID) == [
                "pinStatus", "unpinStatus", "muteStatusThread", "unmuteStatusThread", "reactToStatus",
                "unreactToStatus", "setStatusInteractionPolicy",
            ])
        await #expect(throws: TimelineLoadError.invalidAnswer) {
            try await client.changePost(
                post, action: .policy("reply", PostRule(automatic: .everyone, manual: .followers)))
        }
        #expect(transport.sent.count == actions.count)
    }
}

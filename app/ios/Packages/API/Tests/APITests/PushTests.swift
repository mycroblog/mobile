import Domain
import Foundation
import HTTPTypes
import OpenAPIRuntime
import Testing

@testable import API

struct PushTests {
    private let origin = URL(string: "https://example.invalid")!
    private let endpoint = "https://mobile.mycroblog.dev/push/send/one"

    @Test func subscriptionsBelongToTheGrant() async throws {
        let json = """
            {"id":"server-id","endpoint":"\(endpoint)","alerts":["mention","favourite","boost","follow"],
             "server_key":"vapid"}
            """
        let success = StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8))
        let client = APIClient(origin: origin, transport: success)
        let subscription = try await client.subscribe(endpoint: endpoint, keys: WebPushKeys())
        #expect(subscription.endpoint == endpoint)
        #expect(try await client.pushSubscription()?.serverKey == "vapid")
        #expect(success.sent.map(\.operationID) == ["putPushSubscription", "getPushSubscription"])
        #expect(success.sent.map(\.request.method) == [.put, .get])
        #expect(success.sent.allSatisfy { $0.request.path == "/push/subscription" })

        let missing = StubTransport(
            status: .notFound, contentType: "application/problem+json",
            body: Data(#"{"type":"about:blank","title":"Absent","status":404}"#.utf8))
        let absent = try await APIClient(origin: origin, transport: missing).pushSubscription()
        #expect(absent == nil)
        let removed = StubTransport(status: .noContent, contentType: nil, body: nil)
        try await APIClient(origin: origin, transport: removed).unsubscribe()
        #expect(removed.sent.first?.request.method == .delete)
    }

    @Test func tokenChangeUsesOnlyTheRelayCredentialAndTheSameRegistration() throws {
        let registration = RelayRegistration(id: "one", secret: "test-only", endpoint: endpoint)
        let request = try PushRelay().request("PATCH", registration: registration, body: ["token": "01fa"])
        #expect(request.url?.absoluteString == "https://mobile.mycroblog.dev/push/registrations/one")
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer test-only")
        #expect(request.httpShouldHandleCookies == false)
        let body = try JSONDecoder().decode([String: String].self, from: #require(request.httpBody))
        #expect(body == ["token": "01fa"])
    }

    @Test func onlyTheRegisteredAccountCanResolveTheNotification() throws {
        let file = URL.temporaryDirectory.appending(component: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        let registry = PushRegistry(url: file)
        let first = SignedInAccount(origin: origin, accountID: "a", username: "first", displayName: "First")
        var second = SignedInAccount(origin: origin, accountID: "b", username: "second", displayName: "Second")
        try JSONEncoder().encode([first.id: "one", second.id: "two"]).write(to: file)
        #expect(registry.account(for: "two", among: [first, second]) == second)
        #expect(registry.account(for: "one", among: [second]) == nil)
        #expect(registry.account(for: "unknown", among: [first, second]) == nil)
        second.needsSignIn = true
        #expect(registry.account(for: "two", among: [first, second]) == nil)
    }

    @Test func anOmittedBodyCanUseTheLatestServerNotification() async throws {
        let json = """
            {"id":"one","created_at":"2026-01-02T03:04:05Z","type":"mention","read":false}
            """
        let transport = StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8))
        let item = try await APIClient(origin: origin, transport: transport).notification("one")
        #expect(item.id == "one")
        #expect(transport.sent.first?.request.path == "/notifications/one")
        #expect(PushMessage.alert(for: item) == nil)
        let sender = Account(id: "abc", displayName: [.init(content: .text("Aki"))], handle: nil, avatar: nil)
        let alert = PushMessage.alert(
            for: ServerNotification(id: item.id, kind: item.kind, createdAt: .now, isRead: false, account: sender))
        #expect(alert?.id == item.id)
        #expect(alert?.body.contains("Aki") == true)
    }
}

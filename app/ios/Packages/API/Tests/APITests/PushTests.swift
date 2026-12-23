import Domain
import Foundation
import GeneratedAPI
import HTTPTypes
import OpenAPIRuntime
import Synchronization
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
        let subscription = try await client.subscribe(
            endpoint: endpoint, keys: WebPushKeys(), alerts: ["mention", "event_reminder"])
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

    @Test func aSubscriptionAsksToBeToldOfReadsAndSaysWhetherItIs() async throws {
        for (member, told) in [
            (#","notifications_read":true"#, true), (#","notifications_read":false"#, false), ("", nil),
        ]
            as [(String, Bool?)]
        {
            let json = #"{"id":"server-id","endpoint":"\#(endpoint)","alerts":[],"server_key":"vapid"\#(member)}"#
            let transport = StubTransport(status: .ok, contentType: "application/json", body: Data(json.utf8))
            let subscription = try await APIClient(origin: origin, transport: transport)
                .subscribe(endpoint: endpoint, keys: WebPushKeys(), alerts: ["mention"])
            #expect(subscription.tellsReads == told)
        }
        let request = Components.Schemas.PushSubscriptionRequest(
            endpoint: endpoint, keys: .init(p256dh: "", auth: ""), alerts: [], notificationsRead: true)
        let sent = try JSONSerialization.jsonObject(with: JSONEncoder().encode(request)) as? [String: Any]
        #expect(sent?["notifications_read"] as? Bool == true)
    }

    @Test func aServerThatTakesFewerTypesIsAskedForThoseItTakes() async throws {
        let types = PushTopic.allCases.flatMap(\.kinds).map(\.rawValue)
        let answer = #"{"id":"server-id","endpoint":"\#(endpoint)","alerts":[],"server_key":"vapid"}"#
        let refusals = Mutex(1)
        let transport = StubTransport {
            let refuses = refusals.withLock { left in
                defer { left -= 1 }
                return left > 0
            }
            var fields = HTTPFields()
            fields[.contentType] = refuses ? "application/problem+json" : "application/json"
            let body = refuses ? #"{"type":"about:blank","title":"Too many","status":422}"# : answer
            return (
                HTTPResponse(status: refuses ? .unprocessableContent : .ok, headerFields: fields), HTTPBody(body)
            )
        }
        let subscription = try await APIClient(origin: origin, transport: transport)
            .subscribe(endpoint: endpoint, keys: WebPushKeys(), alerts: types)
        #expect(types.count > 32 && subscription.alerts.count == 32)
        #expect(subscription.alerts == types.filter { !PushTopic.later.map(\.rawValue).contains($0) })
        #expect(transport.sent.count == 2)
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
        #expect(alert?.sentence.contains("Aki") == true)
    }

    @Test func everySubscribedTypeIsWordedWithoutTheServersTitle() {
        let sender = Account(id: "abc", displayName: [.init(content: .text("Aki"))], handle: nil, avatar: nil)
        for kind in PushTopic.allCases.flatMap(\.kinds) {
            #expect(Components.Schemas.NotificationType(rawValue: kind.rawValue) != nil)
            let item = ServerNotification(
                id: "one", kind: kind.rawValue, createdAt: .now, isRead: false, account: sender)
            #expect(PushMessage.alert(for: item) != nil, "\(kind)")
        }
    }

    @Test func theExcerptIsTheWarningBeforeTheTextOfAPost() {
        func excerpt(_ change: (inout Post) -> Void) -> String? {
            var post = Post(
                id: "post", accountID: "abc", visibility: .public, createdAt: .now,
                content: [ContentBlock(kind: .paragraph, runs: [.init(content: .text("Hello\nthere"))])])
            change(&post)
            let sender = Account(id: "abc", displayName: [], handle: "@aki", avatar: nil)
            let page = PostPage(posts: [post], accounts: [sender], entryIDs: ["post"], nextCursor: nil)
            return PushMessage.excerpt(
                of: ServerNotification(id: "one", kind: "mention", createdAt: .now, isRead: false, status: page))
        }
        #expect(excerpt { _ in } == "Hello there")
        #expect(excerpt { $0.contentWarning = [.init(content: .text("Spoiler"))] } == "Spoiler")
        #expect(excerpt { $0.content = [] } == nil)
        let long = excerpt {
            $0.content = [
                ContentBlock(kind: .paragraph, runs: [.init(content: .text(String(repeating: "a", count: 500)))])
            ]
        }
        #expect(long?.count == 200 && long?.hasSuffix("…") == true)
    }

    @Test func aRegistrationOfAnEarlierVersionHasNoRecordedTypes() throws {
        let relay = RelayRegistration(id: "one", secret: "test-only", endpoint: endpoint)
        let entry = try PushRegistration(relay: relay, keys: WebPushKeys(), vapidKey: "vapid", alerts: ["mention"])
        var fields = try #require(
            JSONSerialization.jsonObject(with: JSONEncoder().encode(entry)) as? [String: Any])
        fields["alerts"] = nil
        let old = try JSONDecoder().decode(
            PushRegistration.self, from: JSONSerialization.data(withJSONObject: fields))
        #expect(old.alerts == nil && entry.alerts == ["mention"])
    }
}

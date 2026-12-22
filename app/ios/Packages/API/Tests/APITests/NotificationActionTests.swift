import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct NotificationActionTests {
    @Test func notificationTargetsReachTheReader() async throws {
        let transport = ThreadRequestTests.answer(
            .ok,
            body: """
                {"items":[
                {"id":"one","type":"scheduled_status_failed","read":false,"created_at":"2026-04-01T00:00:00Z","scheduled_status_failure":{"draft_id":"draft","reason":"restricted","publish_at":"2026-04-01T00:00:00Z"}},
                {"id":"two","type":"quote_request","read":false,"created_at":"2026-04-01T00:00:00Z","interaction_request_id":"approval"}
                ]}
                """)
        let page = try await ThreadRequestTests.client(transport).notifications()
        #expect(page.items.first?.details.draftID == "draft")
        #expect(page.items.first?.details.state == "restricted")
        #expect(page.items.last?.details.interactionID == "approval")
    }

    @Test func movingTheMarkerReturnsTheServersUnreadCount() async throws {
        let transport = ThreadRequestTests.answer(.ok, body: #"{"last_read_id":"newer","unread_count":41}"#)
        let client = ThreadRequestTests.client(transport)
        let result = try await client.updateNotificationMarker(through: "older")
        #expect(result.unreadCount == 41)
        #expect(result.lastReadID == "newer")
        #expect(transport.sent.first?.operationID == "updateNotificationMarker")
    }

    @Test func dismissTargetsOnlyOneNotification() async throws {
        let transport = StubTransport(status: .noContent, contentType: nil, body: nil)
        try await ThreadRequestTests.client(transport).dismissNotification("one")
        #expect(transport.sent.first?.request.path?.hasSuffix("/notifications/one/dismiss") == true)
    }

    @Test func severalAreChangedInOneRequest() async throws {
        let transport = StubTransport(status: .noContent, contentType: nil, body: nil)
        try await ThreadRequestTests.client(transport).dismissNotifications(["one", "two"])
        try await ThreadRequestTests.client(transport).readNotifications(["one", "two"])
        #expect(transport.sent.map(\.request.path) == ["/notifications/dismiss", "/notifications/read"])
    }

    @Test func requestedNotificationsStaySeparateFromTheInbox() async throws {
        let transport = ThreadRequestTests.answer(
            .ok,
            body: """
                {"items":[{"id":"id","type":"follow","read":false,"created_at":"2026-04-01T00:00:00Z"}],"next_cursor":"next"}
                """)
        let client = ThreadRequestTests.client(transport)
        let result = try await client.requestedNotifications("someone", cursor: nil)
        #expect(result.items.first?.id == "id")
        #expect(result.cursor == "next")
        #expect(transport.sent.map(\.operationID) == ["listNotificationRequestNotifications"])
    }
}

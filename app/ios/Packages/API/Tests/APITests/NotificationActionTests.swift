import API
import Domain
import Foundation
import HTTPTypes
import Testing

struct NotificationActionTests {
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

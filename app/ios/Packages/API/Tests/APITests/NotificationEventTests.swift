import API
import Domain
import Foundation
import Testing

struct NotificationEventTests {
    @Test func notificationEventsCarryTheSameStatusAsTheThreadAndAnIndependentReadMarker() throws {
        let data = try SharedFixture.data("thread/status.json")
        let status = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        let object: [String: Any] = [
            "id": "notice", "created_at": "2026-01-02T03:04:05Z", "type": "mention", "read": false,
            "status": try #require(status), "account": try #require(status?["account"]),
        ]
        let json = String(decoding: try JSONSerialization.data(withJSONObject: object), as: UTF8.self)
        let wire = """
            event: notification
            data: \(json)

            event: notifications_read
            data: {"id":"notice","last_read_id":"older","unread_count":17}


            """
        var parser = TimelineStreamParser()
        let events = try wire.utf8.compactMap { try parser.consume($0)?.event() }
        guard case .notification(let item) = events.first, case .notificationsRead(let marker) = events.last else {
            Issue.record("Expected a notification and a read event")
            return
        }
        #expect(item.id == "notice")
        #expect(item.kind == "mention")
        #expect(!item.isRead)
        #expect(try item.status == PostPage(decodingStatusJSON: data))
        #expect(item.account == item.status?.items.first?.author)
        #expect(marker.id == "notice")
        #expect(marker.lastReadID == "older")
        #expect(marker.unreadCount == 17)
    }
}

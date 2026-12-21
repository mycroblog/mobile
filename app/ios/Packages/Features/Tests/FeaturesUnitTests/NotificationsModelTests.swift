#if DEBUG
    import Domain
    import Foundation
    import Testing

    @testable import Features

    @MainActor
    struct NotificationsModelTests {
        let context = ReaderContext(origin: URL(string: "https://my.example")!, accountID: "reader")

        @Test func theBadgeIncludesUnreadItemsBeyondTheFirstPage() async throws {
            let model = NotificationsModel(context: context, sync: TimelineFixture.posts)
            await model.observe()
            #expect(model.snapshot.items.count == 1)
            #expect(model.snapshot.hasOlder)
            #expect(model.snapshot.unreadCount == 7)

            let first = try #require(model.snapshot.items.first)
            #expect(first.excerpt == "Weekend reading")
            await model.markRead(first)
            // The fixture never publishes a new snapshot. The badge must not guess the new count.
            #expect(model.snapshot.unreadCount == 7)
        }

        @Test func openingAnUnreadItemOfflineReportsOnlyThatFailedRead() async {
            let model = NotificationsModel(context: context, sync: TimelineFixture.offline)
            await model.observe()
            #expect(model.status == .failed(.unreachable, retryAt: nil))
            #expect(model.failedReads.isEmpty)

            let read = NotificationItem(id: "1", kind: "follow", createdAt: .now, isRead: true)
            let unread = NotificationItem(id: "2", kind: "follow", createdAt: .now, isRead: false)
            await model.markRead(read)
            await model.markRead(unread)
            #expect(model.failedReads == [unread.id])
        }

        @Test func theNotificationNeverRevealsThePostBehindAWarning() async throws {
            let timeline = TimelineFixture.posts.model()
            await timeline.run()
            let post = try #require(timeline.items.first(where: { $0.isContentHidden }))
            let item = NotificationItem(id: "3", kind: "mention", createdAt: .now, isRead: false, status: post)
            #expect(item.excerpt == "Spoilers for the book")
            #expect(item.excerpt != post.post.content.plainText)
        }
    }
#endif

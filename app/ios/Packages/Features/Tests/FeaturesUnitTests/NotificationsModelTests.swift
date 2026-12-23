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
            #expect(model.unreadCount == 7)

            let first = try #require(model.snapshot.items.first)
            #expect(first.excerpt == "Weekend reading")
            await model.markRead(first)
            // The fixture never publishes a new snapshot. The badge must not guess the new count.
            #expect(model.snapshot.unreadCount == 7)
        }

        @Test func openingAnUnreadItemOfflineRemembersOnlyThatFailedRead() async {
            let model = NotificationsModel(context: context, sync: TimelineFixture.offline)
            await model.observe()
            #expect(model.status == .failed(.unreachable, retryAt: nil))
            #expect(model.refused.isEmpty)

            let read = NotificationItem(id: "1", kind: "follow", createdAt: .now, isRead: true)
            let unread = NotificationItem(id: "2", kind: "follow", createdAt: .now, isRead: false)
            await model.markRead(read)
            await model.markRead(unread)
            #expect(model.refused == [unread.id])
        }

        @Test func onlyRepeatedBoostsAndFavouritesOfOnePostAreFoldedInPlace() async throws {
            let model = TimelineFixture.posts.model()
            await model.run()
            let first = try #require(model.items.first)
            let second = try #require(model.items.first { $0.post.id != first.post.id })
            func item(_ id: String, _ kind: String, _ post: TimelineItem?) -> NotificationItem {
                NotificationItem(id: id, kind: kind, createdAt: .now, isRead: id == "1", status: post)
            }
            let input = [
                item("1", "boost", first), item("2", "mention", first), item("3", "favourite", first),
                item("4", "boost", first), item("5", "favourite", first), item("6", "boost", second),
                item("7", "boost", nil), item("8", "boost", nil), item("9", "quote", first),
                item("10", "status", first),
            ]
            let groups = NotificationGroup.rows(input, mentions: false)
            #expect(groups.map(\.first.id) == ["1", "2", "3", "6", "7", "8", "9", "10"])
            #expect(groups.first?.items.map(\.id) == ["1", "4"])
            #expect(groups.first?.summary.isRead == false)
            #expect(NotificationGroup.rows(input, mentions: true).map(\.id) == ["2", "9", "10"])
        }

        @Test func aGroupStaysTheSameWhenItGetsANewMember() async throws {
            let model = TimelineFixture.posts.model()
            await model.run()
            let post = try #require(model.items.first)
            func boost(_ id: String) -> NotificationItem {
                NotificationItem(id: id, kind: "boost", createdAt: .now, isRead: false, status: post)
            }
            let mention = NotificationItem(id: "2", kind: "mention", createdAt: .now, isRead: false, status: post)
            let before = NotificationGroup.rows([mention, boost("1")], mentions: false)
            let after = NotificationGroup.rows([boost("4"), boost("3"), mention, boost("1")], mentions: false)
            #expect(after.map(\.id) == before.reversed().map(\.id))
            #expect(after.first?.items.map(\.id) == ["4", "3", "1"])
            #expect(Set(after.map(\.id)).count == after.count)
        }

        @Test func whatWasAnsweredOutlivesTheRow() async throws {
            let answers = NotificationAnswers()
            answers.perform("1") { "Approved" }
            answers.perform("2") { throw TimelineLoadError.notFound }
            while answers["1"].working || answers["2"].working { await Task.yield() }
            #expect(answers["1"].result == "Approved")
            #expect(answers["2"].result == nil)
            #expect(answers["2"].problem != nil)
        }

        @Test func approvalUsesTheRequestIDAndNeverTheNotificationID() {
            var item = NotificationItem(id: "notice", kind: "reply_request", createdAt: .now, isRead: false)
            #expect(item.requestAction == nil)
            item.details.interactionID = "approval"
            guard case .request(.interaction, "approval", true)? = item.requestAction?(true) else {
                Issue.record("Incorrect approval target")
                return
            }
            #expect(item.community == .interactions)
            item.kind = "supporter_payment_failed"
            #expect(item.accountSection == (ServerFinances.areShown ? .membership : nil))
            #expect(item.profileID == nil)
            item.kind = "moderation_notice"
            #expect(item.community == .moderation)
        }

        @Test func everyTypeOfTheServerHasItsWordsAndANewOneIsUnknown() {
            func item(_ kind: String) -> NotificationItem {
                NotificationItem(id: "1", kind: kind, createdAt: .now, isRead: false)
            }
            #expect(item("made_up_type").type == .unknown)
            #expect(item("made_up_type").knownTitle() == nil)
            for type in NotificationKind.allCases where type != .unknown {
                #expect(item(type.rawValue).knownTitle() != nil, "\(type)")
            }
        }

        @Test func onlyANotificationAboutAnAccountOpensItsProfile() {
            let account = Account(id: "a", displayName: [], handle: "@ann", avatar: nil)
            func item(_ kind: String) -> NotificationItem {
                NotificationItem(id: "1", kind: kind, createdAt: .now, isRead: false, account: account)
            }
            #expect(item("follow").profileID == "a")
            #expect(item("follow_accepted").profileID == "a")
            #expect(item("follow_request").profileID == nil)
            #expect(item("account_moved").profileID == nil)
            #expect(item("relationships_severed").profileID == nil)
            var announcement = item("announcement")
            announcement.details.announcementID = "news"
            #expect(announcement.community == .announcement("news"))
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

import Domain
import Foundation
import Testing

@testable import Features

/// Looking at the list reads it, and its marks stay until the reader leaves.
@MainActor
struct NotificationVisitTests {
    private let server = StubNotifications()
    private let model: NotificationsModel

    init() {
        model = NotificationsModel(
            context: ReaderContext(origin: URL(string: "https://my.example")!, accountID: "reader"), sync: server)
    }

    private func item(_ id: String, _ kind: String = "follow", isRead: Bool = false) -> NotificationItem {
        NotificationItem(id: id, kind: kind, createdAt: .now, isRead: isRead)
    }

    private func look(_ unread: [String], isShown: Bool = true, isOnScreen: Bool = true) -> NotificationVisit.Look {
        NotificationVisit.Look(
            isShown: isShown, isOnScreen: isOnScreen, mentions: false, unread: unread, newest: unread.first,
            unreadCount: unread.count, refused: [])
    }

    private func show(_ items: [NotificationItem], unreadCount: Int) async {
        server.show(items, unreadCount: unreadCount)
        #expect(await eventually { model.snapshot.items == items && model.unreadCount == unreadCount })
    }

    @Test func whatWasUnreadKeepsItsMarkUntilTheListIsLeft() {
        var visit = NotificationVisit()
        #expect(visit.see(look(["2", "1"])) == (true, true))
        #expect(visit.see(look([])) == (true, false))
        #expect(visit.see(look(["3"])) == (true, false))
        let read = ["3", "2", "1", "0"].map { item($0, isRead: true) }
        #expect(visit.shown(read).map(\.isRead) == [false, false, false, true])

        // The app was away, and the reader comes back to the same list.
        #expect(visit.see(look(["4"], isOnScreen: false)).reads == false)
        #expect(visit.see(look(["4"])) == (true, true))
        #expect(visit.marked == ["1", "2", "3", "4"])

        // Another screen covers the list. Its marks go when the reader is back.
        #expect(visit.see(look(["5"], isShown: false)).reads == false)
        #expect(visit.see(look(["5"])) == (true, true))
        #expect(visit.marked == ["5"])
        visit.leave()
        #expect(visit.marked.isEmpty)
    }

    @Test func whatIsReadIsToldOnceForEachChange() async {
        var told: [Set<String>] = []
        let model = NotificationsModel(context: model.context, sync: server) { told.append($0) }
        let observing = Task { await model.observe() }
        defer { observing.cancel() }
        for (items, unread) in [
            ([item("2"), item("1", isRead: true)], 1), ([item("3"), item("2"), item("1", isRead: true)], 2),
            ([item("3"), item("2", isRead: true), item("1", isRead: true)], 1),
        ] {
            server.show(items, unreadCount: unread)
            #expect(await eventually { model.snapshot.items == items })
        }
        #expect(told == [["1"], ["1", "2"]])
    }

    @Test func theWholeListIsReadThroughTheNewestOnce() async {
        let observing = Task { await model.observe() }
        defer { observing.cancel() }
        // What is unread is further down than the list was loaded.
        await show([item("2", isRead: true)], unreadCount: 3)
        model.readListed(mentions: false, anew: true)
        model.readListed(mentions: false, anew: false)
        #expect(await eventually { server.through == ["2"] })

        await show([item("3"), item("2", isRead: true)], unreadCount: 1)
        model.readListed(mentions: false, anew: false)
        #expect(await eventually { server.through == ["2", "3"] })

        await show([item("3", isRead: true)], unreadCount: 0)
        model.readListed(mentions: false, anew: true)
        #expect(server.through == ["2", "3"])
        #expect(server.alone.isEmpty)
    }

    @Test func underMentionsOnlyTheMentionsAreRead() async {
        let observing = Task { await model.observe() }
        defer { observing.cancel() }
        await show([item("3"), item("2", "mention"), item("1", "quote", isRead: true)], unreadCount: 2)
        model.readListed(mentions: true, anew: true)
        #expect(await eventually { server.alone == [["2"]] })
        #expect(server.through.isEmpty)
    }

    @Test(arguments: [false, true]) func whatTheServerDidNotTakeWaitsForTheNextLoad(mentions: Bool) async {
        let observing = Task { await model.observe() }
        defer { observing.cancel() }
        await show([item("1", "mention")], unreadCount: 1)
        func asked() -> Int { mentions ? server.alone.count : server.through.count }

        server.state.withLock { $0.isOffline = true }
        model.readListed(mentions: mentions, anew: true)
        #expect(await eventually { model.refused == ["1"] })
        model.readListed(mentions: mentions, anew: false)
        await model.refresh()
        #expect(model.refused == ["1"])
        #expect(asked() == 1)

        server.state.withLock { $0.isOffline = false }
        await model.retry()
        #expect(model.refused.isEmpty)
        model.readListed(mentions: mentions, anew: false)
        #expect(await eventually { asked() == 2 })
    }
}

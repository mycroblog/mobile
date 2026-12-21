import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct EventModelTests {
    @Test func descriptionOpensOnlyDirectWebLinks() {
        var draft = EventDraft(schedule: .unchanged)
        draft.details = "Visit https://example.org/entry. Skip file:///tmp/x and https://trusted.org@other.org"
        let linked = draft.linkedDescription
        #expect(String(linked.characters) == draft.details)
        #expect(linked.runs.compactMap { $0.link?.absoluteString } == ["https://example.org/entry"])
    }

    @Test func fixedDatePollAndEditsHaveDifferentValidation() {
        let now = Date.now
        let period = EventTime(start: now.addingTimeInterval(10000))
        var draft = EventDraft(schedule: .fixed(period))
        #expect(!draft.isValid(editing: false))
        draft.title = "Book Club"
        #expect(draft.isValid(editing: false))
        draft.schedule = .poll([period, period])
        #expect(!draft.isValid(editing: false))
        draft.schedule = .poll([period])
        #expect(draft.isValid(editing: false))
        #expect(!draft.isValid(editing: true))
        draft.schedule = .unchanged
        #expect(!draft.isValid(editing: false))
        #expect(draft.isValid(editing: true))
        var web = EventPlace(.url)
        web.name = "Watch"
        web.url = "file:///etc/hosts"
        draft.places = [web]
        #expect(!draft.isValid(editing: true))
        web.url = "https://example.org"
        draft.places = [web]
        #expect(draft.isValid(editing: true))
    }

    @Test func aRetryWithTheSameSettingsUsesTheSameKey() {
        var creation = EventCreation()
        var draft = EventDraft(schedule: .unchanged)
        let first = creation.key(for: draft)
        #expect(creation.key(for: draft) == first)
        draft.title = "Updated"
        #expect(creation.key(for: draft) != first)
    }

    @Test func remindersAllowDefaultsAndExplicitOptOut() {
        #expect(EventReminders().isValid)
        #expect(EventReminders(minutes: [], defaults: false).isValid)
        #expect(EventReminders(minutes: [5, 60, 10080], defaults: false).isValid)
        #expect(!EventReminders(minutes: [5, 5], defaults: false).isValid)
        #expect(!EventReminders(minutes: [10081], defaults: false).isValid)
        #expect(!EventReminders(minutes: [4], defaults: false).isValid)
    }

    @Test func aBoardReplyIsScopedToTheEvent() {
        let writer = SignedInAccount(
            origin: URL(string: "https://example.org")!, accountID: "a", username: "a", displayName: "A")
        let author = Account(id: "b", displayName: [], handle: "@b", avatar: nil)
        var post = Post(id: "post", accountID: "b", visibility: .direct, createdAt: .now, content: [])
        post.eventID = "event"
        let draft = PostComposer.newDraft(replyingTo: .init(id: post.id, post: post, author: author), as: writer)
        #expect(draft.eventID == "event")
        #expect(draft.replyTo == post.id)
        #expect(!draft.isNewMessage)
        #expect(draft.text.isEmpty)
    }

    @Test func paginationFollowsAnEmptyFilteredPageAndIgnoresRepeatedCursors() async {
        let rows = PagedRows<Account>()
        await rows.load { _ in ItemsPage([], cursor: "more") }
        #expect(rows.cursor == "more")
        let user = Account(id: "b", displayName: [], handle: "@b", avatar: nil)
        await rows.load(more: true) { cursor in
            #expect(cursor == "more")
            return ItemsPage([user, user], cursor: "more")
        }
        #expect(rows.items == [user])
        #expect(rows.cursor == nil)
    }
}

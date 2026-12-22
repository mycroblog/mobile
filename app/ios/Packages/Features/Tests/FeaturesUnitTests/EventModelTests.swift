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

    @Test func anEditIsSentAsTheDifferenceToTheEventItOpenedWith() throws {
        let author = Account(id: "b", displayName: [], handle: "@b", avatar: nil)
        var settings = EventDraft(schedule: .unchanged)
        settings.title = "Book Club"
        let period = EventTime(start: .now.addingTimeInterval(10000))
        var event = EventInfo(id: "event", settings: settings, organizer: author, dates: period, state: .scheduled)
        event.coorganizerAccess = true
        let original = EventForm(event: event)
        var form = original
        #expect(form == original)
        form.draft.title = "Reading Club"
        #expect(form != original && form.isValid)
        var edited = settings
        edited.title = "Reading Club"
        #expect(form.mutation == .edit(edited, base: settings, organizer: false))
        #expect(EventForm().mutation == nil)
    }

    @Test func removingADateKeepsTheOthersInTheirRows() {
        var form = EventForm()
        form.polling = true
        form.addDate()
        form.addDate()
        let rows = form.dates
        form.dates.removeAll { $0.id == rows[1].id }
        #expect(form.dates == [rows[0], rows[2]])
        #expect(form.submission.schedule == .poll([rows[0].dates, rows[2].dates]))
    }

    @Test func onlyPeopleWhoMayComeAwaitApproval() {
        let account = Account(id: "b", displayName: [], handle: "@b", avatar: nil)
        #expect(EventPerson(account, answer: .going).awaitsApproval)
        #expect(EventPerson(account, answer: .maybe).awaitsApproval)
        #expect(!EventPerson(account, answer: .declined).awaitsApproval)
        #expect(!EventPerson(account, answer: .going, approved: true).awaitsApproval)
        #expect(!EventPerson(account, answer: .going, organizes: true).awaitsApproval)
    }

    @Test func aTimeZoneIsFoundByItsCityAndItsDistanceFromGreenwich() {
        let summer = Date(timeIntervalSince1970: 1_751_000_000)
        let locale = Locale(identifier: "en_US")
        let kolkata = TimeZoneChoice("Asia/Kolkata", at: summer, locale: locale)
        #expect(kolkata.offset == "GMT+5:30" && kolkata.city == "Kolkata")
        let newYork = TimeZoneChoice("America/New_York", at: summer, locale: locale)
        #expect(newYork.offset == "GMT−4:00" && newYork.city == "New York")
        #expect(newYork.matches("new y") && newYork.matches("America/") && !newYork.matches("Tokyo"))
    }

    @Test func aFailedSearchForPeopleIsRunAgainWithTheSameText() async {
        let user = Account(id: "b", displayName: [], handle: "@b", avatar: nil)
        let search = PeopleSearch()
        search.text = " bob "
        let first = search.request
        await search.run(after: .zero) { _ in throw TimelineLoadError.unreachable }
        #expect(search.error != nil && search.answered.isEmpty)
        search.retry()
        #expect(search.request != first)
        await search.run(after: .zero) { term in
            #expect(term == "bob")
            return [user]
        }
        #expect(search.error == nil && search.results == [user] && search.answered == "bob")
    }
}

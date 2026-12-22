import Domain
import Foundation
import Testing

@testable import Features

@MainActor
struct PostPresenterTests {
    private func item(_ id: String, favourites: Int = 0) -> TimelineItem {
        var post = Post(
            id: id, accountID: "author", createdAt: Date(timeIntervalSince1970: 0), content: [])
        post.counts.favourites = favourites
        return TimelineItem(id: "boost-of-" + id, post: post, author: StubSocial.person("author"))
    }

    @Test func aSheetAndItsTextStayWhenThePostLeavesTheList() async throws {
        let model = StubSocial().model
        let presenter = PostPresenter()
        presenter.present(.edit, for: item("1"), open: { _ in })
        let opened = try #require(presenter.request)
        let edit = try #require(opened.edit)
        await edit.load(using: model)
        #expect(!edit.changed)
        edit.source.text = "Typed"

        // A newer record shows in the sheet, which stays the same one.
        presenter.update(item("1", favourites: 3))
        #expect(presenter.request?.item.post.counts.favourites == 3)
        #expect(presenter.request?.id == opened.id)
        // Another post does not replace it, and neither does the post leaving the store.
        presenter.update(item("2"))
        presenter.update(nil)
        #expect(presenter.request?.item.post == item("1", favourites: 3).post)
        #expect(presenter.request?.edit?.source.text == "Typed")
        #expect(presenter.request?.edit?.changed == true)
        #expect(presenter.open(asSheet: true) != nil)
        #expect(presenter.open(asSheet: false) == nil)
    }

    @Test func aPostWithoutALanguageIsNotChangedByOpeningItsEditor() async {
        let stub = StubSocial()
        stub.sourceLanguage = "und"
        let edit = PostEdit(postID: "1")
        await edit.load(using: stub.model)
        #expect(edit.source.language.isEmpty)
        #expect(!edit.changed)
        edit.source.language = "ja"
        #expect(edit.changed)
        edit.source.language = ""
        #expect(!edit.changed)
    }

    @Test func thereIsOneSheetOrQuestionAtATime() {
        let presenter = PostPresenter()
        presenter.present(.report, for: item("1"), open: { _ in })
        presenter.present(.delete, for: item("2"), open: { _ in })
        #expect(presenter.open(asSheet: true) == nil)
        #expect(presenter.open(asSheet: false)?.item.post.id == "2")
        presenter.close()
        #expect(presenter.request == nil)
    }

    @Test func howAnActionWentOutlivesTheRowUntilTheListHasANewerPost() async {
        let presenter = PostPresenter()
        let listed = item("1").post
        var answered = listed
        answered.counts.boosts = 1
        presenter.work(on: "1").answered(answered, to: listed)
        presenter.work(on: "1").choices = [1]
        #expect(presenter.work(on: "1").post(listed) == answered)
        #expect(presenter.work(on: "1").choices == [1])
        #expect(presenter.work(on: "2").choices.isEmpty)
        var newer = listed
        newer.counts.boosts = 5
        #expect(presenter.work(on: "1").post(newer) == newer)
    }

    @Test func onlySomeoneNotFollowedIsOfferedToFollowBack() async throws {
        let service = StubSocial()
        service.following = ["friend"]
        let model = service.model
        #expect(model.followBack("friend") == nil, "nothing is offered before the relationship is known")
        try await model.loadRelationships(["friend", "stranger"])
        #expect(model.followBack("friend") == .following)
        #expect(model.followBack("stranger") == .offered)
        #expect(model.followBack("me") == nil)
        try await model.follow("stranger", enabled: true)
        #expect(model.followBack("stranger") == .following)
        #expect(service.changes == ["stranger"])
    }

    @Test func whatTheReaderOpenedIsTheSameInEveryList() {
        let model = StubSocial().model
        model.toggleContentWarning(of: "1")
        model.toggleMedia(of: "2")
        #expect(model.openedContentWarnings == ["1"])
        #expect(model.shownMedia == ["2"])
        model.toggleContentWarning(of: "1")
        #expect(model.openedContentWarnings.isEmpty)
    }

    /// How many of `rows` are drawn again when `changed` takes their place. A row compares as SwiftUI does.
    private func redrawn<Row: Equatable>(_ rows: [Row], _ changed: [Row]) -> Int {
        zip(rows, changed).filter { $0 != $1 }.count
    }

    @Test func aChangedPostDrawsOnlyItsOwnRowAgain() {
        let before = (0..<20).map { item(String($0)) }
        var after = before
        after[7] = item("7", favourites: 1)
        #if os(iOS)
            // Each time the list is made, its rows get new closures.
            func feed(_ items: [TimelineItem]) -> [FeedPostRow] {
                items.map { item in
                    FeedPostRow(
                        item: item, contentOpen: false, mediaShown: false, toggleContent: {}, toggleMedia: {},
                        remember: { _ in }, open: { _ in })
                }
            }
            #expect(redrawn(feed(before), feed(before)) == 0)
            #expect(redrawn(feed(before), feed(after)) == 1)
        #endif

        func notifications(_ items: [TimelineItem]) -> [NotificationSummary] {
            items.map {
                NotificationSummary(
                    item: NotificationItem(
                        id: $0.id, kind: "mention", createdAt: $0.post.createdAt, isRead: true, status: $0))
            }
        }
        #expect(redrawn(notifications(before), notifications(after)) == 1)

        func conversations(_ items: [TimelineItem]) -> [ConversationSummary] {
            items.map {
                ConversationSummary(
                    conversation: Conversation(id: $0.id, accounts: [], latest: $0, unread: false), reader: "me")
            }
        }
        #expect(redrawn(conversations(before), conversations(after)) == 1)
    }
}

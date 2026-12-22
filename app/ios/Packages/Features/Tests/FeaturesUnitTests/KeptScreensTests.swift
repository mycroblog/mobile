import Domain
import Foundation
import Testing

@testable import Features

/// What a window keeps of its screens across a switch of accounts and the end of the process.
@MainActor
struct KeptScreensTests {
    static let origin = URL(string: "https://my.example")!
    let one = ReaderContext(origin: origin, accountID: "one")
    let two = ReaderContext(origin: origin, accountID: "two")

    @Test func whatWasEnteredAndChosenIsRestoredForItsAccount() {
        var saved = ""
        let screens = KeptScreens()
        screens.connect("") { saved = $0 }
        let search = SearchInput(text: "#books", query: "#book", scope: .tags)
        KeptScreen(.tab(.search), in: one, of: screens).state.search = search
        KeptScreen(.tab(.search), in: two, of: screens).state.search = SearchInput(text: "yuki")
        KeptScreen(.profile("p"), in: one, of: screens).state.scope = .tagged("books")

        let restored = KeptScreens()
        restored.connect(saved) { saved = $0 }
        #expect(KeptScreen(.tab(.search), in: one, of: restored).state.search == search)
        #expect(KeptScreen(.tab(.search), in: two, of: restored).state.search?.text == "yuki")
        #expect(KeptScreen(.profile("p"), in: one, of: restored).state.scope == .tagged("books"))
        #expect(KeptScreen(.profile("p"), in: two, of: restored).state == ScreenState())

        restored.keep(only: [two])
        #expect(KeptScreen(.tab(.search), in: one, of: restored).state.search == nil)
        #expect(KeptScreen(.tab(.search), in: two, of: restored).state.search != nil)
    }

    @Test func aScreenOpenedAgainStartsAnew() {
        let screens = KeptScreens()
        screens.connect("") { _ in }
        let place = ReadingPosition(anchorID: "row")
        let profile: KeptScreen? = KeptScreen(.profile("p"), in: one, of: screens)
        let bookmarks: KeptScreen? = KeptScreen(.tab(.bookmarks), in: one, of: screens)
        let elsewhere: KeptScreen? = KeptScreen(.profile("p"), in: two, of: screens)
        for screen in [profile, bookmarks, elsewhere] { screen.keep(place, in: "list", pages: 3) }

        var navigation = PostNavigation()
        navigation.openPage(.profile("p"))
        navigation.push(.followers("p"))
        screens.keep(Set(navigation.openScreens), in: one)
        #expect(profile.place(in: "list") == ListPlace(list: "list", position: place, pages: 3))
        #expect(profile.place(in: "another list") == nil)

        navigation.close()
        screens.keep(Set(navigation.openScreens), in: one)
        #expect(profile.place(in: "list") == nil)
        #expect(bookmarks.place(in: "list") != nil)
        #expect(elsewhere.place(in: "list") != nil)
    }

    @Test func aListGoesBackOnceAndOnlyThenTellsWhereItIs() {
        let top = ListTop()
        var reached: [String] = []
        top.changed = { reached.append($0) }
        #expect(top.restore("5", rows: [], loaded: false) == nil)
        top.reached("1")
        #expect(reached.isEmpty, "the start of a list that is not back yet is not where the reader is")
        #expect(top.restore("5", rows: ["1", "5"], loaded: false) == "5")
        #expect(top.restore("5", rows: ["1", "5"], loaded: true) == nil)
        top.reached("5")
        #expect(reached == ["5"])

        let gone = ListTop()
        #expect(gone.restore("5", rows: ["1"], loaded: true) == nil)
        #expect(gone.isRestored)
    }

    @Test func aRestoredListReadsThePagesItsPlaceNeeds() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let model = service.model
        let results = SocialResults()
        let place = ListPlace(list: "bookmarks", position: ReadingPosition(anchorID: "row"), pages: 3)
        let following = Task { await results.follow(.bookmarks, using: model, restoring: place) }
        #expect(await eventually { results.pages == 3 })
        following.cancel()
        #expect(feeds.loads == [3])

        let rows = PagedRows<Account>()
        rows.show(stored: ["1", "2", "3"].map(StubSocial.person), pages: 2)
        await rows.load { cursor in
            cursor == nil
                ? ItemsPage([StubSocial.person("1")], cursor: "next")
                : ItemsPage([StubSocial.person("2")], cursor: "end")
        }
        #expect(rows.items.map(\.id) == ["1", "2"])
        #expect(rows.cursor == "end")
    }
}

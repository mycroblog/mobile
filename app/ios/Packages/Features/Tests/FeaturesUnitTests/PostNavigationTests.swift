import Domain
import Foundation
import Testing

@testable import Features

/// The posts the reader opened from a timeline: opening one from the timeline replaces what was open, opening one from
/// a thread goes on top of it, going back returns to the post below, closing returns to the timeline; the scene keeps
/// them through a width change and the end of the process.
@MainActor
struct PostNavigationTests {
    static let first = "f"
    static let reply = "r1"
    static let other = "g"

    @Test func aParentThreadRestoresItsPlaceEvenAfterTheSystemPopsAReply() throws {
        let context = ReaderContext(origin: URL(string: "https://my.example")!, accountID: "reader")
        let list = ThreadPositions.list(.home, in: context)
        let other = ThreadPositions.list(nil, in: context)
        var saved = ""
        let positions = ThreadPositions()
        positions.connect("") { saved = $0 }
        var navigation = PostNavigation()
        navigation.open(Self.first)
        let place = ReadingPosition(anchorID: "reply-5", offset: -95.5)
        positions[list, Self.first] = place
        positions[other, Self.first] = place
        let before = navigation.rawValue
        navigation.push(Self.reply)
        positions[list, Self.reply] = ReadingPosition(anchorID: "reply-7", offset: 32)
        navigation.path.removeLast()
        #expect(navigation.rawValue == before, "a place is no part of what the root observes")
        positions.keep(navigation, of: list)

        let restored = ThreadPositions()
        restored.connect(saved) { saved = $0 }
        #expect(restored[list, Self.first] == place)
        #expect(restored[list, Self.reply] == nil)
        navigation.open(Self.other)
        restored.keep(navigation, of: list)
        #expect(restored[list, Self.first] == nil)
        #expect(restored[other, Self.first] == place)
        restored.keep(only: [])
        #expect(restored[other, Self.first] == nil)
        #expect(PostNavigation(rawValue: "+ f r1")?.path == [.thread(Self.reply)])
    }

    @Test func theTappedRowKeepsItsDistanceAndStaysVisibleAfterReflow() throws {
        let geometry = PostListGeometry()
        geometry.inset = 60
        geometry.height = 500
        geometry.frames["earlier"] = CGRect(x: 0, y: -100, width: 380, height: 88)
        geometry.frames["first"] = CGRect(x: 0, y: 10, width: 380, height: 190)
        geometry.frames["opened"] = CGRect(x: 0, y: 200, width: 380, height: 200)
        #expect(geometry.top == ReadingPosition(anchorID: "first", offset: 50))
        let tap = try #require(geometry.position(at: "opened"))
        #expect(tap.offset == -140)
        geometry.frames["opened"] = CGRect(x: 0, y: 60, width: 800, height: 110)
        #expect(geometry.correction(for: tap) == -140)
        geometry.height = 100
        #expect(geometry.correction(for: tap) == -56)
        geometry.frames["opened"] = nil
        #expect(geometry.correction(for: tap) == nil)
    }

    @Test func aTapDoesNotLoseTheOpenedRowOrRepositionItOnReturn() throws {
        let geometry = PostListGeometry()
        geometry.viewport(top: 50, height: 500, offset: 300, contentHeight: 1400)
        geometry.appear(saved: nil, focus: nil, ids: ["first", "opened"])
        geometry.measure("first", frame: CGRect(x: 0, y: 10, width: 340, height: 120))
        geometry.measure("opened", frame: CGRect(x: 0, y: 130, width: 340, height: 150))
        geometry.beginInteraction(moved: false)
        let place = try #require(geometry.position(at: "opened"))
        geometry.remember(place)
        geometry.endInteraction(firstID: "first", isThread: false) { _ in Issue.record("A tap is not a scroll") }
        geometry.disappear()
        geometry.appear(saved: ReadingPosition(anchorID: "first"), focus: nil, ids: ["first", "opened"])
        #expect(geometry.adjustment() == nil)
        geometry.contentChanged(ids: ["new", "first", "opened"], focus: nil)
        geometry.viewport(top: 50, height: 500, offset: 400, contentHeight: 1500)
        #expect(geometry.adjustment() == nil)
        // An image above the anchor changes size after the navigation has completed.
        geometry.measure("opened", frame: CGRect(x: 0, y: 180, width: 340, height: 150))
        #expect(geometry.adjustment() == .offset(450))
        #expect(geometry.adjustment() == nil)
        geometry.viewport(top: 50, height: 500, offset: 450, contentHeight: 1550)
        geometry.measure("opened", frame: CGRect(x: 0, y: 130, width: 340, height: 150))
        #expect(geometry.adjustment() == nil)
    }

    @Test func nativeScrollToTopDoesNotRestoreThePreviousRowAfterReflow() {
        let geometry = PostListGeometry()
        geometry.appear(saved: ReadingPosition(anchorID: "older"), focus: nil, ids: ["latest", "older"])
        geometry.viewport(top: 60, height: 500, offset: 900, contentHeight: 2000)
        geometry.measure("older", frame: CGRect(x: 0, y: 60, width: 380, height: 100))
        geometry.beginAnimation(from: 900)
        geometry.measure("older", frame: nil)
        geometry.measure("latest", frame: CGRect(x: 0, y: 60, width: 380, height: 240))
        #expect(geometry.adjustment() == nil)
        var cleared = false
        var showedPending = false
        geometry.endInteraction(
            firstID: "latest", isThread: false, finalOffset: 0, onTop: { showedPending = true },
            save: { cleared = $0 == nil }
        )
        #expect(cleared && showedPending)
        geometry.viewport(top: 60, height: 500, offset: 0, contentHeight: 2200)
        geometry.contentChanged(ids: ["new", "latest", "older"], focus: nil)
        #expect(geometry.adjustment() == nil)
    }

    @Test func scrollingWithoutPhaseCallbacksCannotChaseAnAlignedBookmark() {
        let geometry = PostListGeometry()
        geometry.viewport(top: 60, height: 500, offset: 900, contentHeight: 2000)
        geometry.appear(saved: ReadingPosition(anchorID: "old"), focus: nil, ids: ["new", "old"])
        geometry.measure("old", frame: CGRect(x: 0, y: 60, width: 380, height: 100))
        #expect(geometry.adjustment() == nil)

        // The bookmarked row moves down the screen, then the lazy stack discards it.
        geometry.viewport(top: 60, height: 500, offset: 700, contentHeight: 2000)
        geometry.measure("old", frame: CGRect(x: 0, y: 260, width: 380, height: 100))
        #expect(geometry.adjustment() == nil)
        geometry.measure("old", frame: nil)
        geometry.measure("new", frame: CGRect(x: 0, y: 30, width: 380, height: 250))
        geometry.viewport(top: 60, height: 500, offset: 30, contentHeight: 2100)
        #expect(geometry.adjustment() == nil)
        var arrivals = 0
        geometry.viewport(top: 60, height: 500, offset: 0, contentHeight: 2100) {
            arrivals += 1
            geometry.returnToTop()
        }
        geometry.viewport(top: 60, height: 500, offset: 0, contentHeight: 2150) { arrivals += 1 }
        #expect(arrivals == 1)
        #expect(geometry.adjustment() == nil)
    }

    @Test func aChangeOfInsetBeforeIdleDoesNotUndoANativeTopScroll() {
        let geometry = PostListGeometry()
        geometry.appear(saved: nil, focus: nil, ids: ["latest", "old"])
        geometry.viewport(top: 100, height: 460, offset: 900, contentHeight: 2000)
        geometry.remember(ReadingPosition(anchorID: "old"))
        geometry.beginAnimation(from: 900)
        geometry.viewport(top: 100, height: 460, offset: 0, contentHeight: 2000)
        geometry.viewport(top: 60, height: 500, offset: 40, contentHeight: 2100)
        var pinned = false
        var cleared = false
        geometry.endInteraction(
            firstID: "latest", isThread: false, finalOffset: 40, onTop: { pinned = true },
            save: { cleared = $0 == nil })
        #expect(pinned && cleared)
        geometry.contentChanged(ids: ["incoming", "latest", "old"], focus: nil)
        geometry.measure("incoming", frame: CGRect(x: 0, y: 60, width: 380, height: 240))
        #expect(geometry.adjustment() == nil)
    }

    @Test func scrollingAwayFromAClampedBookmarkDoesNotSeekItAgain() {
        let geometry = PostListGeometry()
        geometry.viewport(top: 60, height: 500, offset: 900, contentHeight: 1400)
        geometry.appear(saved: ReadingPosition(anchorID: "last"), focus: nil, ids: ["new", "last"])
        geometry.measure("last", frame: CGRect(x: 0, y: 400, width: 380, height: 160))
        #expect(geometry.adjustment() == nil)
        geometry.viewport(top: 60, height: 500, offset: 200, contentHeight: 1400)
        geometry.measure("last", frame: nil)
        geometry.measure("new", frame: CGRect(x: 0, y: 20, width: 380, height: 120))
        #expect(geometry.adjustment() == nil)
    }

    @Test func aDragInterruptingANativeScrollOwnsTheNextPosition() {
        let geometry = PostListGeometry()
        geometry.appear(saved: nil, focus: nil, ids: ["first", "second"])
        geometry.viewport(top: 60, height: 500, offset: 800, contentHeight: 1800)
        geometry.beginAnimation(from: 800)
        geometry.viewport(top: 60, height: 500, offset: 0, contentHeight: 1800)
        geometry.beginInteraction(moved: true)
        geometry.viewport(top: 60, height: 500, offset: 500, contentHeight: 1800)
        geometry.measure("second", frame: CGRect(x: 0, y: 25, width: 380, height: 280))
        var saved: ReadingPosition?
        geometry.endInteraction(
            firstID: "first", isThread: false, finalOffset: 500, onTop: { Issue.record("Drag interrupted the scroll") },
            save: { saved = $0 })
        #expect(saved == ReadingPosition(anchorID: "second", offset: 35))
    }

    @Test func explicitReselectionCancelsAPendingSeekBeforeTheNextMeasurement() {
        let geometry = PostListGeometry()
        geometry.viewport(top: 50, height: 500, offset: 300, contentHeight: 2000)
        geometry.appear(saved: ReadingPosition(anchorID: "old"), focus: nil, ids: ["new", "old"])
        geometry.measure("new", frame: CGRect(x: 0, y: 0, width: 380, height: 100))
        #expect(geometry.adjustment() == .locate("old"))
        geometry.returnToTop()
        geometry.measure("old", frame: CGRect(x: 0, y: 600, width: 380, height: 130))
        #expect(geometry.adjustment() == nil)
        geometry.disappear()
        geometry.appear(saved: nil, focus: nil, ids: ["new", "old"])
        #expect(geometry.adjustment() == nil)
    }

    @Test func threadAndNonTopAnimationsDoNotClearTheReadingPosition() {
        for isThread in [true, false] {
            let geometry = PostListGeometry()
            geometry.viewport(top: 50, height: 500, offset: 400, contentHeight: 1900)
            geometry.appear(saved: ReadingPosition(anchorID: "old"), focus: isThread ? "old" : nil, ids: ["old"])
            geometry.beginAnimation(from: 400)
            geometry.endInteraction(firstID: "old", isThread: isThread, finalOffset: isThread ? 0 : 180) { _ in
                Issue.record("This scroll must preserve the saved row")
            }
            geometry.measure("old", frame: CGRect(x: 0, y: 200, width: 360, height: 120))
            #expect(geometry.adjustment() == .offset(550))
        }
    }

    @Test func locatingAnUnmeasuredAnchorIsCancelledByTheNextGesture() {
        let geometry = PostListGeometry()
        let place = ReadingPosition(anchorID: "reply", offset: -45)
        geometry.appear(saved: place, focus: "focus", ids: ["focus", "reply"])
        geometry.viewport(top: 40, height: 480, offset: 10, contentHeight: 1800)
        geometry.measure("focus", frame: CGRect(x: 0, y: 30, width: 340, height: 250))
        #expect(geometry.adjustment() == .locate("reply"))
        #expect(geometry.adjustment() == nil)
        geometry.beginInteraction(moved: true)
        geometry.measure("reply", frame: CGRect(x: 0, y: 280, width: 340, height: 300))
        #expect(geometry.adjustment() == nil)
        geometry.endInteraction(firstID: "focus", isThread: true) {
            #expect($0 == ReadingPosition(anchorID: "focus", offset: 10))
        }
        #expect(geometry.adjustment() == nil)
    }

    @Test func focusIsInitialOnlyAndResizeAccountsForInsetsExactlyOnce() {
        let geometry = PostListGeometry()
        geometry.appear(saved: nil, focus: "focus", ids: ["parent", "focus"])
        geometry.viewport(top: 50, height: 500, offset: 0, contentHeight: 1500)
        geometry.measure("focus", frame: CGRect(x: 0, y: 200, width: 360, height: 150))
        #expect(geometry.adjustment() == .offset(150))
        geometry.measure("focus", frame: CGRect(x: 0, y: 50, width: 360, height: 150))
        geometry.viewport(top: 50, height: 500, offset: 150, contentHeight: 1500)
        #expect(geometry.adjustment() == nil)
        geometry.viewport(top: 75, height: 300, offset: 100, contentHeight: 1400)
        geometry.measure("focus", frame: CGRect(x: 0, y: 75, width: 720, height: 80))
        #expect(geometry.adjustment() == nil)
        geometry.remember(nil)
        geometry.disappear()
        geometry.appear(saved: nil, focus: "focus", ids: ["parent", "focus"])
        geometry.measure("focus", frame: CGRect(x: 0, y: 230, width: 720, height: 80))
        #expect(geometry.adjustment() == nil)
    }

    @Test func nothingIsOpenAtFirst() {
        let navigation = PostNavigation()

        #expect(navigation.selection == nil)
        #expect(navigation.path.isEmpty)
        #expect(!navigation.isPostOnTop)
    }

    @Test func openingAPostFromTheTimelineShowsIt() {
        var navigation = PostNavigation()

        navigation.open(Self.first)

        #expect(navigation.selection == Self.first)
        #expect(navigation.isPostOnTop)
    }

    @Test func aPostOpenedFromAThreadGoesOnTopAndBackReturnsBelowIt() {
        var navigation = PostNavigation()
        navigation.open(Self.first)

        navigation.push(Self.reply)
        #expect(navigation.path == [.thread(Self.reply)])
        #expect(navigation.selection == Self.first)

        navigation.back()
        #expect(navigation.path.isEmpty)
        #expect(navigation.isPostOnTop)

        navigation.back()
        #expect(!navigation.isPostOnTop)
    }

    @Test func openingAnotherPostFromTheTimelineReplacesWhatWasOpen() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)

        navigation.open(Self.other)

        #expect(navigation.selection == Self.other)
        #expect(navigation.path.isEmpty)
    }

    @Test func closingReturnsToTheTimeline() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)

        navigation.close()

        #expect(navigation.selection == nil)
        #expect(navigation.path.isEmpty)
        #expect(!navigation.isPostOnTop)
    }

    @Test func aScreenOpenedFromAThreadGoesOverItAndIsRestored() throws {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)
        navigation.push(.profile("ann"))
        navigation.push(.hashtag("tea"))
        #expect(navigation.path == [.thread(Self.reply), .profile("ann"), .hashtag("tea")])
        #expect(navigation.topRoute == .hashtag("tea"))
        #expect(navigation.page == nil)

        var restored = try #require(PostNavigation(rawValue: navigation.rawValue))
        #expect(restored == navigation)
        restored.back()
        #expect(restored.topRoute == .profile("ann"))
        restored.back()
        #expect(restored.topRoute == nil)
        #expect(restored.path == [.thread(Self.reply)])
    }

    @Test func aPostOpenedFromAProfileGoesOverIt() {
        var navigation = PostNavigation()
        navigation.openPage(.profile("ann"))
        navigation.push(Self.reply)
        #expect(navigation.page?.root == .profile("ann"))
        #expect(navigation.detailPath == [.thread(Self.reply)])

        navigation.detailPath = []
        #expect(navigation.topRoute == .profile("ann"))
    }

    @Test func theStackOfTheDetailHoldsWhatIsOverAPostAndOverAProfile() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.detailPath = [.profile("ann")]
        #expect(navigation.path == [.profile("ann")])
        navigation.openPage(.profile("bob"))
        #expect(navigation.detailPath.isEmpty)
        navigation.detailPath = [.hashtag("tea")]
        #expect(navigation.pagePath == [.hashtag("tea")])
        #expect(navigation.path.isEmpty)
    }

    @Test func aScreenOpenedFromTheListIsTheDetailAndBackReturnsToTheList() throws {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.openPage(.hashtag("tea"))
        #expect(navigation.selection == nil)
        #expect(navigation.isPostOnTop)
        navigation.push(.thread(Self.other))
        #expect(navigation.pagePath == [.thread(Self.other)])
        #expect(PostNavigation(rawValue: navigation.rawValue) == navigation)
        navigation.back()
        #expect(navigation.topRoute == .hashtag("tea"))
        navigation.back()
        #expect(navigation == PostNavigation())
    }

    @Test func aCompactStackShowsTheSameAsTheSplitView() {
        var navigation = PostNavigation()
        #expect(navigation.routes(notifications: false).isEmpty)
        navigation.open(Self.first)
        navigation.push(.profile("ann"))
        #expect(navigation.routes(notifications: false) == [.thread(Self.first), .profile("ann")])
        #expect(navigation.routes(notifications: true) == [.notification(Self.first), .profile("ann")])

        navigation.show([.thread(Self.first), .profile("ann"), .followers("ann")], notifications: false)
        #expect(navigation.selection == Self.first)
        #expect(navigation.path == [.profile("ann"), .followers("ann")])
        navigation.show([.thread(Self.first)], notifications: false)
        #expect(navigation.selection == Self.first && navigation.path.isEmpty)
        navigation.show([.hashtag("tea"), .thread(Self.other)], notifications: false)
        #expect(navigation.routes(notifications: false) == [.hashtag("tea"), .thread(Self.other)])
        navigation.show([], notifications: false)
        #expect(navigation == PostNavigation())
    }

    @Test func theSceneRestoresTheOpenPosts() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)
        navigation.push(Self.other)

        let restored = PostNavigation(rawValue: navigation.rawValue)

        #expect(restored == navigation)
        #expect(PostNavigation(rawValue: PostNavigation().rawValue) == PostNavigation())
    }
}

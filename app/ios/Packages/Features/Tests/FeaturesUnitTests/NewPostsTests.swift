import Domain
import Foundation
import Testing

@testable import Features

/// The count of new posts above the reader, and a pull to refresh, which ends at the newest post unless the reader left
/// the top meanwhile.
@MainActor
struct NewPostsTests {
    @Test func postsWaitUntilTheReaderReachesTheNewest() {
        var posts = NewPosts()
        posts.change(to: ["b", "a"], follow: false)
        #expect(posts.waiting(in: ["b", "a"]) == 0)
        posts.change(to: ["d", "c", "b", "a"], follow: false)
        #expect(posts.waiting(in: ["d", "c", "b", "a"]) == 2)
        posts.reach(["d", "c", "b", "a"])
        #expect(posts.waiting(in: ["d", "c", "b", "a"]) == 0)
        posts.change(to: ["e", "d"], follow: true)
        #expect(posts.waiting(in: ["e", "d"]) == 0)
    }

    @Test func aPullSettlesOnceWhenTheListHoldsWhatItRead() {
        var posts = NewPosts()
        posts.pulled(from: "a", to: "c")
        #expect(posts.settle(in: ["b", "a"]) == nil)
        #expect(posts.settle(in: ["d", "c", "b", "a"]) == "a")
        #expect(posts.settle(in: ["d", "c", "b", "a"]) == nil)
    }

    /// A list of "new" over "old", scrolled `offset` from its top, with "old" at `y` below an inset of 60.
    private func list(offset: CGFloat, oldAt y: CGFloat) -> PostListGeometry {
        let geometry = PostListGeometry()
        geometry.appear(saved: nil, focus: nil, ids: ["old", "older"])
        geometry.viewport(top: 60, height: 500, offset: offset, contentHeight: 2000)
        geometry.measure("old", frame: CGRect(x: 0, y: y, width: 380, height: 200))
        geometry.measure("older", frame: CGRect(x: 0, y: y + 200, width: 380, height: 200))
        return geometry
    }

    @Test func aPulledListGoesToTheTopAlsoWhenTheNewPostsPushedItDown() {
        let ids = ["new", "old", "older"]
        #expect(list(offset: 0, oldAt: 60).pulled(from: "old", ids: ids))
        #expect(list(offset: 300, oldAt: 60).pulled(from: "old", ids: ids))
        #expect(!list(offset: 400, oldAt: -40).pulled(from: "old", ids: ids), "the reader scrolled into the post")
        #expect(!list(offset: 550, oldAt: -190).pulled(from: "old", ids: ids))
        #expect(!list(offset: 600, oldAt: -240).pulled(from: "old", ids: ids), "the reader is at an older post")
    }

    @Test func postsThatArriveAtTheTopKeepTheListThere() {
        let old = ["old", "older"]
        let ids = ["new", "old", "older"]
        #expect(list(offset: 0, oldAt: 60).arrived(over: old, ids: ids))
        #expect(!list(offset: 40, oldAt: 20).arrived(over: old, ids: ids), "the reader left the top")
        #expect(!list(offset: 0, oldAt: 60).arrived(over: old, ids: old + ["oldest"]), "an older page came")
        #expect(!list(offset: 0, oldAt: 60).arrived(over: old, ids: ["older"]), "the first post went away")
        let kept = list(offset: 0, oldAt: 60)
        kept.remember(ReadingPosition(anchorID: "older"))
        #expect(!kept.arrived(over: old, ids: ids), "a place to keep wins")
    }

    @Test func postsThatArriveUnderAFingerAtTheTopShowWhenItLetsGo() {
        let ids = ["new", "old", "older"]
        let geometry = list(offset: 0, oldAt: 60)
        geometry.beginInteraction(moved: true)
        #expect(!geometry.arrived(over: ["old", "older"], ids: ids))
        geometry.viewport(top: 60, height: 500, offset: 200, contentHeight: 2200)
        geometry.endInteraction(firstID: "new", isThread: false) { _ in }
        #expect(geometry.finishPull(ids: ids))
    }

    @Test func aPullWaitsForTheScrollToEnd() {
        let ids = ["new", "old", "older"]
        let geometry = list(offset: 0, oldAt: 60)
        geometry.beginInteraction(moved: true)
        #expect(!geometry.pulled(from: "old", ids: ids))
        geometry.viewport(top: 60, height: 500, offset: 300, contentHeight: 2300)
        geometry.endInteraction(firstID: "new", isThread: false) { _ in }
        #expect(geometry.finishPull(ids: ids))
        #expect(!geometry.finishPull(ids: ids))
    }

    @Test func aListThatRestsAtItsTopForgetsThePlaceWhateverRowWasMeasuredLast() {
        let geometry = list(offset: 0, oldAt: 60)
        geometry.beginInteraction(moved: true)
        var saved: ReadingPosition? = ReadingPosition(anchorID: "old")
        geometry.endInteraction(firstID: "new", isThread: false, finalOffset: 0) { saved = $0 }
        #expect(saved == nil)
    }
}

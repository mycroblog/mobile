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
        var navigation = PostNavigation()
        navigation.open(Self.first)
        let place = ReadingPosition(anchorID: "reply-5", offset: -95.5)
        navigation.positions[Self.first] = place
        navigation.push(Self.reply)
        navigation.positions[Self.reply] = ReadingPosition(anchorID: "reply-7", offset: 32)
        var restored = try #require(PostNavigation(rawValue: navigation.rawValue))
        #expect(restored == navigation)
        restored.path.removeLast()
        #expect(restored.positions == [Self.first: place])
        restored.open(Self.other)
        #expect(restored.positions.isEmpty)
        #expect(PostNavigation(rawValue: "+ f r1")?.top == Self.reply)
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

    @Test func nothingIsOpenAtFirst() {
        let navigation = PostNavigation()

        #expect(navigation.selection == nil)
        #expect(navigation.path.isEmpty)
        #expect(navigation.top == nil)
        #expect(!navigation.isPostOnTop)
    }

    @Test func openingAPostFromTheTimelineShowsIt() {
        var navigation = PostNavigation()

        navigation.open(Self.first)

        #expect(navigation.selection == Self.first)
        #expect(navigation.top == Self.first)
        #expect(navigation.isPostOnTop)
    }

    @Test func aPostOpenedFromAThreadGoesOnTopAndBackReturnsBelowIt() {
        var navigation = PostNavigation()
        navigation.open(Self.first)

        navigation.push(Self.reply)
        #expect(navigation.top == Self.reply)
        #expect(navigation.path == [OpenedPost(id: Self.reply)])
        #expect(navigation.selection == Self.first)

        navigation.back()
        #expect(navigation.top == Self.first)
        #expect(navigation.path.isEmpty)
        #expect(navigation.isPostOnTop)

        navigation.back()
        #expect(navigation.top == nil)
        #expect(!navigation.isPostOnTop)
    }

    @Test func openingAnotherPostFromTheTimelineReplacesWhatWasOpen() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)

        navigation.open(Self.other)

        #expect(navigation.selection == Self.other)
        #expect(navigation.path.isEmpty)
        #expect(navigation.top == Self.other)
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

    @Test func theSceneRestoresTheOpenPosts() {
        var navigation = PostNavigation()
        navigation.open(Self.first)
        navigation.push(Self.reply)
        navigation.push(Self.other)

        let restored = PostNavigation(rawValue: navigation.rawValue)

        #expect(restored == navigation)
        #expect(restored?.top == Self.other)
        #expect(PostNavigation(rawValue: PostNavigation().rawValue) == PostNavigation())
    }
}

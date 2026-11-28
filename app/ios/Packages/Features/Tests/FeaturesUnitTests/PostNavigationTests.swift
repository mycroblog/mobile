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

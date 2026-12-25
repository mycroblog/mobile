import CoreGraphics
import Testing

@testable import Features

/// Where the row of a compact post rests and how far a finger takes it (#246). A distance is toward the trailing
/// edge: a swipe to the left, where the reader reads from the left, is a negative one.
struct SwipeTrackTests {
    /// Four actions behind each edge.
    private static let strip: CGFloat = 272

    private func track(open: SwipeTrack.Side? = nil, leading: CGFloat = strip, trailing: CGFloat = strip) -> SwipeTrack
    {
        SwipeTrack(leading: leading, trailing: trailing, open: open)
    }

    @Test func aRowRestsClosedOrWithTheActionsOfOneSideOut() {
        #expect(track().rest == 0)
        #expect(track(open: .trailing).rest == -Self.strip)
        #expect(track(open: .leading).rest == Self.strip)
        #expect(SwipeTrack().open == nil)
        #expect(SwipeTrack().rest == 0)
    }

    @Test func aSwipeToTheLeftShowsTheTrailingActionsAndOneToTheRightTheLeadingOnes() {
        #expect(SwipeTrack.side(at: -1) == .trailing)
        #expect(SwipeTrack.side(at: 1) == .leading)
        #expect(SwipeTrack.side(at: 0) == nil)
        #expect(track().position(dragged: -100) == -100)
        #expect(track().position(dragged: 100) == 100)
    }

    @Test func theRowFollowsTheFingerFromWhereItRests() {
        #expect(track(open: .trailing).position(dragged: 100) == -172)
        #expect(track(open: .trailing).position(dragged: Self.strip) == 0)
        #expect(track(open: .leading).position(dragged: -100) == 172)
        #expect(track().position(dragged: 0) == 0)
    }

    @Test(arguments: [CGFloat(1), 100, 2000])
    func pastTheActionsTheRowOnlyGivesALittle(_ past: CGFloat) {
        let given = past * SwipeTrack.resistance
        #expect(SwipeTrack.resistance == 0.2)
        #expect(abs(track().position(dragged: -(Self.strip + past)) - -(Self.strip + given)) < 0.001)
        #expect(abs(track().position(dragged: Self.strip + past) - (Self.strip + given)) < 0.001)
        #expect(abs(track(open: .trailing).position(dragged: -past) - -(Self.strip + given)) < 0.001)
        #expect(abs(track(open: .leading).position(dragged: past) - (Self.strip + given)) < 0.001)
    }

    @Test func aSideWithoutActionsOnlyGivesALittle() {
        let track = track(leading: 0)
        #expect(abs(track.position(dragged: 100) - 100 * SwipeTrack.resistance) < 0.001)
        #expect(track.settled(dragged: 100, velocity: 0) == nil)
        #expect(track.settled(dragged: 100, velocity: 1000) == nil)
        #expect(track.settled(dragged: -200, velocity: 0) == .trailing)
    }

    @Test func aSlowFingerLeavesTheActionsOutPastTheirHalf() {
        #expect(track().settled(dragged: -137, velocity: 0) == .trailing)
        #expect(track().settled(dragged: -135, velocity: 0) == nil)
        #expect(track().settled(dragged: 137, velocity: 0) == .leading)
        #expect(track().settled(dragged: 135, velocity: 0) == nil)
        // The actions that are out stay out, or go back, by the same half.
        #expect(track(open: .trailing).settled(dragged: 135, velocity: 0) == .trailing)
        #expect(track(open: .trailing).settled(dragged: 137, velocity: 0) == nil)
        #expect(track(open: .leading).settled(dragged: -135, velocity: 0) == .leading)
        #expect(track(open: .leading).settled(dragged: -137, velocity: 0) == nil)
        #expect(track(open: .trailing).settled(dragged: 0, velocity: 0) == .trailing)
    }

    @Test func aFlickDecidesByItsDirection() {
        #expect(SwipeTrack.flick == 300)
        // A short flick brings the actions out.
        #expect(track().settled(dragged: -30, velocity: -301) == .trailing)
        #expect(track().settled(dragged: 30, velocity: 301) == .leading)
        // At the speed of a flick or under it, the distance decides.
        #expect(track().settled(dragged: -30, velocity: -300) == nil)
        #expect(track().settled(dragged: 30, velocity: 300) == nil)
        // A flick back sends the row back, however far it is out.
        #expect(track().settled(dragged: -200, velocity: 400) == nil)
        #expect(track().settled(dragged: 200, velocity: -400) == nil)
        #expect(track(open: .trailing).settled(dragged: 10, velocity: 400) == nil)
        #expect(track(open: .leading).settled(dragged: -10, velocity: -400) == nil)
        // A flick further out keeps the actions out.
        #expect(track(open: .trailing).settled(dragged: -5, velocity: -400) == .trailing)
        #expect(track(open: .leading).settled(dragged: 5, velocity: 400) == .leading)
    }

    /// A long swipe ends where a short one does: with the actions out, for the reader to tap one.
    @Test(arguments: [CGFloat(0), -200, -5000])
    func aLongSwipeOnlyBringsTheActionsOut(_ velocity: CGFloat) {
        #expect(track().settled(dragged: -2000, velocity: velocity) == .trailing)
        #expect(track().settled(dragged: 2000, velocity: -velocity) == .leading)
        #expect(track(open: .trailing).settled(dragged: -2000, velocity: velocity) == .trailing)
        #expect(track(open: .leading).settled(dragged: 2000, velocity: -velocity) == .leading)
    }
}

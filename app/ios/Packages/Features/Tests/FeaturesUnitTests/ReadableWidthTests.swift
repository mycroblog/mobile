import CoreGraphics
import Testing

@testable import Features

struct ReadableWidthTests {
    @Test func aWideWindowCentresTheColumnAndANarrowOneFillsIt() {
        #expect(ReadableWidth.margin(of: 640, in: 1000) == 180)
        #expect(ReadableWidth.margin(of: 640, in: 390) == nil)
        #expect(ReadableWidth.margin(of: 640, in: 660) == nil)
        #expect(ReadableWidth.margin(of: 640, in: 0) == nil, "before the list has a size")
        #expect(ReadableWidth.margin(of: 1200, in: 1000) == nil, "large text")
    }
}

/// The margins of a list, which it measures from the edges of its view (#265).
struct ListRoomTests {
    @Test func theMarginsHoldTheInsetsOfTheSafeArea() throws {
        let sidebar = try #require(ListRoom(width: 1096, leading: 280, trailing: 0).margins(of: 640))
        #expect(sidebar == (508, 228))
        let even = try #require(ListRoom(width: 1032).margins(of: 640))
        #expect(even == (196, 196))
    }

    @Test func aNarrowListKeepsItsOwnMargins() {
        #expect(ListRoom(width: 576, leading: 62, trailing: 62).margins(of: 640) == nil)
    }
}

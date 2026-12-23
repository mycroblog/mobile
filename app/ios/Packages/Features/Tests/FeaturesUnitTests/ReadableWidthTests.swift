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

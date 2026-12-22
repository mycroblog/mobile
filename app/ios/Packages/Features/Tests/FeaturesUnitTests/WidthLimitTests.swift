import SwiftUI
import Testing

@testable import Features

@MainActor
struct WidthLimitTests {
    @Test("Content is offered no more than the limit, and is not asked to fill it")
    func offersUpToTheLimit() {
        let layout = WidthLimit(70)
        #expect(layout.limited(ProposedViewSize(width: 300, height: 20)).width == 70)
        #expect(layout.limited(ProposedViewSize(width: 40, height: 20)).width == 40)
        #expect(layout.limited(.unspecified).width == 70)
        #expect(layout.limited(ProposedViewSize(width: 300, height: 20)).height == 20)
    }
}

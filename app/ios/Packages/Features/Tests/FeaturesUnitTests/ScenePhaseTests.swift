import SwiftUI
import Testing

@testable import Features

@MainActor
struct ScenePhaseTests {
    @Test func aStreamEndsInTheBackgroundAndNotWhileTheAppIsInactive() {
        #expect(ScenePhase.active.isOnScreen)
        #expect(ScenePhase.inactive.isOnScreen)
        #expect(!ScenePhase.background.isOnScreen)
    }
}

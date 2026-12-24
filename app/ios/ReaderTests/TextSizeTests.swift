import Domain
import Foundation
import SwiftUI
import Testing
import UIKit

@testable import Features

/// The text size of the app reaches the windows of a scene and what they present.
@MainActor
@Suite(.serialized)
struct TextSizeTests {
    @Test func theSystemsSizeIsTheDefaultAndAChoiceIsKept() throws {
        let suite = DefaultsSuite()
        let defaults = try #require(UserDefaults(suiteName: suite.name))
        #expect(TextSize.chosen(in: defaults) == .system)
        defaults.set(TextSize.large.rawValue, forKey: TextSize.key)
        #expect(TextSize.chosen(in: defaults) == .large)
        defaults.set("huge", forKey: TextSize.key)
        #expect(TextSize.chosen(in: defaults) == .system)
    }

    @Test func aChoiceReachesTheScreenAndItsSheetAndSystemTakesItBack() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let seen = Seen()
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: Screen(seen: seen))
        TextSize.system.apply(to: scene)
        window.makeKeyAndVisible()
        defer {
            TextSize.system.apply(to: scene)
            window.isHidden = true
        }
        #expect(await eventually { seen.screen != nil && seen.sheet != nil })
        let system = seen.screen

        for (choice, size) in [
            (TextSize.small, DynamicTypeSize.small), (.standard, .large), (.large, .xLarge), (.extraLarge, .xxxLarge),
        ] {
            choice.apply(to: scene)
            #expect(await eventually { seen.screen == size && seen.sheet == size }, "\(choice)")
        }
        TextSize.system.apply(to: scene)
        #expect(await eventually { seen.screen == system && seen.sheet == system })
    }

    private final class Seen {
        var screen: DynamicTypeSize?
        var sheet: DynamicTypeSize?
    }

    private struct Screen: View {
        let seen: Seen
        var body: some View {
            Probe { seen.screen = $0 }
                .sheet(isPresented: .constant(true)) { Probe { seen.sheet = $0 } }
        }
    }

    private struct Probe: View {
        let see: (DynamicTypeSize) -> Void
        @Environment(\.dynamicTypeSize) private var size
        var body: some View { Text("Text").onChange(of: size, initial: true) { see(size) } }
    }
}

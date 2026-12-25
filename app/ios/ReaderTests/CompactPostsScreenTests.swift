import AppData
import Domain
import Foundation
import Observation
import SwiftUI
import Testing
import UIKit

@testable import Features

/// The compact layout on the screen (#246): the rows of a list follow the choice that the device keeps at once, and
/// the post opened in its thread keeps its row of actions. The menu of a row of actions is a control of UIKit named
/// `more-<post>`, so a window that has none for a post shows no row of actions for it.
@MainActor
@Suite(.serialized)
struct CompactPostsScreenTests {
    /// Shows `view` in a window of the app while `act` runs.
    private static func showing(_ view: some View, act: (UIWindow) async throws -> Void) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view)
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        try await act(window)
    }

    /// The posts whose row of actions `view` draws.
    private static func rowsOfActions(in view: UIView) -> Set<String> {
        var posts = Set(view.subviews.flatMap { rowsOfActions(in: $0) })
        if let name = view.accessibilityIdentifier, name.hasPrefix("more-") {
            posts.insert(String(name.dropFirst("more-".count)))
        }
        return posts
    }

    /// The posts whose row of actions `window` draws, once they are `expected` or after a while.
    private static func rowsOfActions(in window: UIWindow, become expected: Set<String>) async -> Set<String> {
        _ = await eventually { rowsOfActions(in: window) == expected }
        return rowsOfActions(in: window)
    }

    /// The choice as a screen above the posts hands it down.
    @Observable final class Choice {
        var compact = false
    }

    private struct Chosen<Content: View>: View {
        let choice: Choice
        @ViewBuilder let content: Content
        var body: some View { content.environment(\.compactPosts, choice.compact) }
    }

    @Test func aChangeOfTheChoiceShowsInAnOpenListAtOnce() async throws {
        let defaults = UserDefaults.standard
        let kept = defaults.object(forKey: CompactPosts.key)
        defaults.removeObject(forKey: CompactPosts.key)
        defer { defaults.set(kept, forKey: CompactPosts.key) }
        let session = try ReaderSessionTests.session(suite: DefaultsSuite())
        let ids = ["p3", "p2", "p1"]
        let items = ids.map {
            TimelineItem(id: $0, post: StubTimelineSource.post($0), author: StubTimelineSource.author)
        }
        let list = ScrollView {
            LazyVStack(spacing: 0) {
                ForEach(items) { item in
                    FeedPostRow(
                        item: item, contentOpen: false, mediaShown: false, toggleContent: {}, toggleMedia: {},
                        remember: { _ in }, open: { _ in })
                }
            }
        }
        .environment(\.socialModel, StubSocial().model)
        .environment(\.postPresenter, PostPresenter())
        .modifier(ReaderDisplay(account: nil, session: session))

        try await Self.showing(list) { window in
            // Nobody chose: the rows are what they were.
            #expect(await Self.rowsOfActions(in: window, become: Set(ids)) == Set(ids))
            defaults.set(true, forKey: CompactPosts.key)
            #expect(await Self.rowsOfActions(in: window, become: []) == [])
            defaults.set(false, forKey: CompactPosts.key)
            #expect(await Self.rowsOfActions(in: window, become: Set(ids)) == Set(ids))
        }
    }

    @Test func thePostOpenedInItsThreadKeepsItsRowOfActions() async throws {
        let posts = StubPostSource(threads: ["f": ["r1", "r2"]])
        posts.ancestors = ["f": ["a1"]]
        let social = StubSocial().model
        let model = ThreadModel(
            postID: "f", context: social.account.context,
            sync: TimelineSync(store: try TimelineStore.inMemory(), source: StubTimelineSource(), postSource: posts))
        let running = Task { await model.run() }
        defer { running.cancel() }
        #expect(await eventually { model.wasLoaded && model.items.map(\.id) == ["a1", "f", "r1", "r2"] })

        let choice = Choice()
        let thread = Chosen(choice: choice) {
            NavigationStack {
                ThreadScreen(model: model, open: { _ in }, back: {}, savedPosition: { nil }, savePosition: { _ in })
            }
            .environment(\.socialModel, social)
            .environment(\.postPresenter, PostPresenter())
        }

        try await Self.showing(thread) { window in
            let all: Set = ["a1", "f", "r1", "r2"]
            #expect(await Self.rowsOfActions(in: window, become: all) == all)
            choice.compact = true
            #expect(await Self.rowsOfActions(in: window, become: ["f"]) == ["f"])
            choice.compact = false
            #expect(await Self.rowsOfActions(in: window, become: all) == all)
        }
    }
}

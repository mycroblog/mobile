import Domain
import Foundation
import SwiftUI

/// Where the reader was in the threads that a window has open, by the list they were opened from and by post. Nothing
/// observes it: a thread reads its place when it appears, so that keeping a place makes nothing again.
final class ThreadPositions {
    private var places: [String: [String: ReadingPosition]] = [:]
    private var save: ((String) -> Void)?

    /// Takes what the scene kept, once, and gives it every change from then on.
    func connect(_ saved: String, save: @escaping (String) -> Void) {
        guard self.save == nil else { return }
        self.save = save
        places = (try? JSONDecoder().decode([String: [String: ReadingPosition]].self, from: Data(saved.utf8))) ?? [:]
    }

    subscript(list: String, postID: String) -> ReadingPosition? {
        get { places[list]?[postID] }
        set {
            guard places[list]?[postID] != newValue else { return }
            places[list, default: [:]][postID] = newValue
            changed()
        }
    }

    /// Forgets the threads of `list` that `navigation` does not have open: opened again, they start at their post.
    func keep(_ navigation: PostNavigation, of list: String) {
        guard let old = places[list] else { return }
        let open = navigation.openPosts
        let kept = old.filter { open.contains($0.key) }
        guard kept.count != old.count else { return }
        places[list] = kept.isEmpty ? nil : kept
        changed()
    }

    /// Forgets the lists of every context but `contexts`.
    func keep(only contexts: [ReaderContext]) {
        let kept = places.filter { entry in contexts.contains { entry.key.hasSuffix(" " + $0.key) } }
        guard kept.count != places.count else { return }
        places = kept
        changed()
    }

    static func list(_ timeline: PublicTimeline?, in context: ReaderContext) -> String {
        (timeline?.rawValue ?? "notifications") + " " + context.key
    }

    private func changed() {
        guard let data = try? JSONEncoder().encode(places) else { return }
        save?(String(decoding: data, as: UTF8.self))
    }
}

extension EnvironmentValues {
    @Entry var threadPositions: ThreadPositions?
}

/// Keeps the places and the screens with the scene. It is apart from the root, which a change of the stored text would make again.
struct KeepsPlaces: ViewModifier {
    let positions: ThreadPositions
    let screens: KeptScreens
    @SceneStorage("RootView.threadPositions") private var saved = ""
    @SceneStorage("RootView.screens") private var savedScreens = ""

    func body(content: Content) -> some View {
        positions.connect(saved) { saved = $0 }
        screens.connect(savedScreens) { savedScreens = $0 }
        return content.environment(\.threadPositions, positions).environment(\.keptScreens, screens)
    }
}

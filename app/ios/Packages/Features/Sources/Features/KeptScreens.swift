import Domain
import Foundation
import SwiftUI

/// What the reader entered and chose on the screens that a window has open, and where they were in their lists, by
/// screen. Nothing observes it: a screen reads its part when it appears, so that keeping a place makes nothing again.
final class KeptScreens {
    private var states: [String: [String: ScreenState]] = [:]
    private var save: ((String) -> Void)?

    /// Takes what the scene kept, once, and gives it every change from then on.
    func connect(_ saved: String, save: @escaping (String) -> Void) {
        guard self.save == nil else { return }
        self.save = save
        states = (try? JSONDecoder().decode([String: [String: ScreenState]].self, from: Data(saved.utf8))) ?? [:]
    }

    fileprivate subscript(context: ReaderContext, screen: String) -> ScreenState {
        get { states[context.key]?[screen] ?? ScreenState() }
        set {
            guard self[context, screen] != newValue else { return }
            states[context.key, default: [:]][screen] = newValue == ScreenState() ? nil : newValue
            changed()
        }
    }

    /// Forgets the screens of `context` that are not in `open`: opened again, they start anew. The screens of the
    /// destinations are always open.
    func keep(_ open: Set<SocialRoute>, in context: ReaderContext) {
        guard let old = states[context.key] else { return }
        let keys = Set((open + TopLevelDestination.allCases.map(SocialRoute.tab)).map(Self.key))
        let kept = old.filter { keys.contains($0.key) }
        guard kept.count != old.count else { return }
        states[context.key] = kept.isEmpty ? nil : kept
        changed()
    }

    /// Forgets the screens of every context but `contexts`.
    func keep(only contexts: [ReaderContext]) {
        let keys = Set(contexts.map(\.key))
        let kept = states.filter { keys.contains($0.key) }
        guard kept.count != states.count else { return }
        states = kept
        changed()
    }

    /// The rows where the reader is in the lists of `context`.
    func places(in context: ReaderContext) -> [String] {
        states[context.key]?.values.compactMap { $0.place?.position.anchorID } ?? []
    }

    fileprivate static func key(_ screen: SocialRoute) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        // Every case holds strings only, which always encode.
        return (try? encoder.encode(screen)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }

    private func changed() {
        guard let data = try? JSONEncoder().encode(states) else { return }
        save?(String(decoding: data, as: UTF8.self))
    }
}

struct ScreenState: Codable, Equatable {
    var search: SearchInput?
    /// The chosen part of a profile.
    var scope: ProfileScope?
    var place: ListPlace?
}

struct SearchInput: Codable, Equatable {
    enum Scope: String, Codable { case accounts, tags, posts }

    var text = ""
    /// What was asked for last, which is not yet the text while the reader types.
    var query = ""
    var scope = Scope.accounts
}

/// Where the reader was in a list, and how many pages it had, without which that place may be missing.
struct ListPlace: Codable, Equatable {
    /// The list the place is in. A screen shows one at a time.
    let list: String
    var position: ReadingPosition
    var pages = 1
}

/// The part of ``KeptScreens`` that belongs to one screen.
struct KeptScreen: Equatable {
    private let screens: KeptScreens
    private let context: ReaderContext
    private let screen: String

    init(_ screen: SocialRoute, in context: ReaderContext, of screens: KeptScreens) {
        self.screens = screens
        self.context = context
        self.screen = KeptScreens.key(screen)
    }

    var state: ScreenState {
        get { screens[context, screen] }
        nonmutating set { screens[context, screen] = newValue }
    }

    static func == (one: Self, other: Self) -> Bool {
        one.screens === other.screens && one.context == other.context && one.screen == other.screen
    }
}

extension KeptScreen? {
    func place(in list: String) -> ListPlace? {
        guard let place = self?.state.place, place.list == list else { return nil }
        return place
    }

    func keep(_ position: ReadingPosition?, in list: String, pages: Int = 1) {
        self?.state.place = position.map { ListPlace(list: list, position: $0, pages: max(pages, 1)) }
    }
}

extension EnvironmentValues {
    @Entry var keptScreens: KeptScreens?
    @Entry var keptScreen: KeptScreen?
}

extension View {
    /// Names the screen, so that what the reader does on it is kept with the window.
    func keepsScreen(_ screen: SocialRoute, in context: ReaderContext?) -> some View {
        modifier(KeepsScreen(screen: screen, context: context))
    }

    /// Keeps the place in a `List` whose rows carry ``SwiftUI/View/keepsRow(_:)``. `loaded` says that the rows are
    /// those of the server, so that a place they do not have is gone.
    func keepsPlace(in list: String, rows ids: [String], loaded: Bool, pages: Int = 1) -> some View {
        modifier(KeepsPlace(list: list, ids: ids, loaded: loaded, pages: pages))
    }

    func keepsRow(_ id: String) -> some View { modifier(KeepsRow(id: id)) }
}

private struct KeepsScreen: ViewModifier {
    let screen: SocialRoute
    let context: ReaderContext?
    @Environment(\.keptScreens) private var screens

    func body(content: Content) -> some View {
        content.environment(
            \.keptScreen, screens.flatMap { kept in context.map { KeptScreen(screen, in: $0, of: kept) } })
    }
}

/// Follows the row at the top of a list. Until the list is back at its kept place, the rows that pass the top are not
/// where the reader is.
final class ListTop {
    private(set) var isRestored = false
    var changed: (String) -> Void = { _ in }

    /// The row to scroll to, once.
    func restore(_ anchor: String?, rows ids: [String], loaded: Bool) -> String? {
        guard !isRestored else { return nil }
        guard let anchor else {
            isRestored = true
            return nil
        }
        let isHere = ids.contains(anchor)
        isRestored = isHere || loaded
        return isHere ? anchor : nil
    }

    func reached(_ id: String) {
        if isRestored { changed(id) }
    }
}

extension EnvironmentValues {
    @Entry fileprivate var listTop: ListTop?
}

private struct KeepsPlace: ViewModifier {
    static let space = "KeepsPlace"

    private struct Rows: Equatable {
        let ids: [String]
        let loaded: Bool
    }

    let list: String
    let ids: [String]
    let loaded: Bool
    let pages: Int
    @State private var top = ListTop()
    @Environment(\.keptScreen) private var kept
    @Environment(\.tabReselection) private var tabReselection

    func body(content: Content) -> some View {
        top.changed = { id in
            kept.keep(id == ids.first ? nil : ReadingPosition(anchorID: id), in: list, pages: pages)
        }
        return ScrollViewReader { proxy in
            content
                .coordinateSpace(.named(Self.space))
                .environment(\.listTop, top)
                .onChange(of: tabReselection) { kept.keep(nil, in: list) }
                .onChange(of: Rows(ids: ids, loaded: loaded), initial: true) {
                    let anchor = kept.place(in: list)?.position.anchorID
                    if let id = top.restore(anchor, rows: ids, loaded: loaded) { proxy.scrollTo(id, anchor: .top) }
                }
        }
    }
}

private struct KeepsRow: ViewModifier {
    let id: String
    @Environment(\.listTop) private var top

    func body(content: Content) -> some View {
        content.onGeometryChange(for: Bool.self) { row in
            let frame = row.frame(in: .named(KeepsPlace.space))
            return frame.minY <= 1 && frame.maxY > 1
        } action: { isAtTop in
            if isAtTop { top?.reached(id) }
        }
    }
}

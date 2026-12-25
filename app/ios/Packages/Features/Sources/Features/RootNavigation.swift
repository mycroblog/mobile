import Domain
import Foundation

/// A window saves destinations rather than tab indices, so rearrangement or rotation never changes
/// the displayed destination. Its More stack remains independent of a directly selected tab.
struct RootNavigation: Hashable, Sendable, RawRepresentable {
    private(set) var selection: RootSelection
    private(set) var overflowDestination: TopLevelDestination?

    init(selection: RootSelection = .destination(.home), overflowDestination: TopLevelDestination? = nil) {
        self.selection = selection
        self.overflowDestination = overflowDestination
    }

    func resolved(in layout: NavigationLayout) -> Self {
        var resolved = self
        if let overflowDestination, !layout.menu.contains(overflowDestination) {
            resolved.overflowDestination = nil
        }
        switch selection {
        case .destination(let value):
            let destination = layout.contains(value) ? value : layout.first
            resolved.selection = .destination(destination)
            if layout.menu.contains(destination) { resolved.overflowDestination = destination }
        case .overflowList:
            if layout.menu.isEmpty { resolved.selection = .destination(layout.first) }
        }
        return resolved
    }

    /// Where a launch of the app opens a window that shows this: at the first place of the order, unless a screen is
    /// open over the destination, which the person returns to.
    func launched(in layout: NavigationLayout, hasOpenScreen: Bool) -> Self {
        let restored = resolved(in: layout)
        if hasOpenScreen, restored.selection == selection { return restored }
        return Self(selection: .destination(layout.first), overflowDestination: overflowDestination)
            .resolved(in: layout)
    }

    func tab(in layout: NavigationLayout) -> RootSelection {
        let current = resolved(in: layout)
        if case .destination(let value) = current.selection, layout.bar.contains(value) { return .destination(value) }
        return .overflowList
    }

    /// The composer belongs to the visible reader, including a timeline opened through More.
    func composerContext(
        _ context: ReaderContext?,
        reader: (TopLevelDestination, ReaderContext) -> PostNavigation?
    ) -> ReaderContext? {
        guard let context, context.isSignedIn, case .destination(let destination) = selection,
            destination == .home || destination == .notifications || destination.publicTimeline != nil,
            let stack = reader(destination, context), !stack.isOpen
        else { return nil }
        return context
    }

    /// More has its own stack. Only a second tap on a visible destination targets its list.
    func reselectedDestination(_ tab: RootSelection, in layout: NavigationLayout) -> TopLevelDestination? {
        guard case .destination(let destination) = tab, selection == tab, layout.bar.contains(destination)
        else { return nil }
        return destination
    }

    mutating func select(tab: RootSelection, in layout: NavigationLayout) {
        self = resolved(in: layout)
        if tab == .overflowList {
            selection = overflowDestination.map(RootSelection.destination) ?? .overflowList
        } else {
            selection = tab
        }
        self = resolved(in: layout)
    }

    mutating func openMenu(_ destination: TopLevelDestination?) {
        overflowDestination = destination
        selection = destination.map(RootSelection.destination) ?? .overflowList
    }

    init?(rawValue: String) {
        let parts = rawValue.split(separator: " ", omittingEmptySubsequences: false).map(String.init)
        guard (1...2).contains(parts.count), let selection = RootSelection(rawValue: parts[0]) else { return nil }
        let overflow = parts.count == 2 && !parts[1].isEmpty ? TopLevelDestination(rawValue: parts[1]) : nil
        self.init(selection: selection, overflowDestination: overflow)
    }

    var rawValue: String {
        "\(selection.rawValue) \(overflowDestination?.rawValue ?? "")"
    }
}

/// Recheck the selected origin and account after the sheet closes. Another window may
/// have signed out, changed the public server or renewed a credential meanwhile.
enum AccountChoice {
    case show(ReaderContext)
    case addHere(ReaderContext)
    case chooseServer

    enum Action: Equatable {
        case show(String)
        case signIn(URL)
        case chooseServer
    }

    func resolve(accounts: [SignedInAccount], guest: ReaderContext?) -> Action? {
        switch self {
        case .show(let context):
            if !context.isSignedIn {
                return context == guest ? .show(ReaderSession.readerSelection) : nil
            }
            guard let account = accounts.first(where: { $0.context == context }) else { return nil }
            return account.needsSignIn ? .signIn(account.origin) : .show(account.id)
        case .addHere(let context):
            guard context == guest || accounts.contains(where: { $0.context == context }) else { return nil }
            return .signIn(context.origin)
        case .chooseServer: return .chooseServer
        }
    }
}

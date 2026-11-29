import Domain

/// The posts open from one top-level destination, for each context a window has shown: every account, and the server
/// read without one, keeps its own stack (ADR-0007 §3). A scene saves it and restores it when the system relaunches
/// the app (ADR-0009 §3).
struct ContextNavigations: Hashable, Sendable, RawRepresentable {
    /// The stacks, by the key of their context.
    private var navigations: [String: PostNavigation]

    init() {
        navigations = [:]
    }

    /// The posts open in `context`; none when it has not opened any.
    subscript(context: ReaderContext) -> PostNavigation {
        get { navigations[context.key] ?? PostNavigation() }
        set { navigations[context.key] = newValue.selection == nil ? nil : newValue }
    }

    /// Drops the stacks of every context but `contexts`: of the accounts signed out, and of a server no longer read.
    mutating func keep(only contexts: some Sequence<ReaderContext>) {
        let keys = Set(contexts.map(\.key))
        navigations = navigations.filter { keys.contains($0.key) }
    }

    /// One line per context, in the order of their keys: the key, a tab, then the PostNavigation.
    init?(rawValue: String) {
        navigations = [:]
        for line in rawValue.split(separator: "\n") {
            let parts = line.split(separator: "\t", maxSplits: 1).map(String.init)
            guard parts.count == 2, let navigation = PostNavigation(rawValue: parts[1]) else { continue }
            navigations[parts[0]] = navigation
        }
    }

    var rawValue: String {
        navigations.sorted { $0.key < $1.key }.map { $0.key + "\t" + $0.value.rawValue }.joined(separator: "\n")
    }
}

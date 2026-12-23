import Domain
import Foundation
import Observation

extension TopLevelDestination {
    init?(place: String) {
        switch place {
        case "voice_rooms": self = .voice
        case "local": self = .localTimeline
        case "federated": self = .federatedTimeline
        case "direct_messages": self = .directMessages
        default: self.init(rawValue: place)
        }
    }
}

/// The divider is a movable row too. Keep unavailable places in storage so a server change is reversible.
struct NavigationOrder: Equatable, Sendable {
    enum Row: Hashable, Sendable {
        case place(TopLevelDestination)
        case divider
    }

    private(set) var rows: [Row]
    var divider: Int { rows.firstIndex(of: .divider) ?? rows.count }

    init(server: ServerNavigation?) {
        if let server {
            self.init(
                rows: server.bar.compactMap(TopLevelDestination.init(place:)).map(Row.place)
                    + [.divider] + server.menu.compactMap(TopLevelDestination.init(place:)).map(Row.place))
        } else {
            self.init(rows: TopLevelDestination.allCases.map(Row.place) + [.divider])
        }
    }

    init(rows: [Row]) {
        var seen = Set<Row>()
        self.rows = (rows + [.divider] + TopLevelDestination.allCases.map(Row.place)).filter {
            (ServerFinances.areShown || $0 != .place(.funding)) && seen.insert($0).inserted
        }
    }

    mutating func move(_ row: Row, by offset: Int) {
        guard let index = rows.firstIndex(of: row), rows.indices.contains(index + offset) else { return }
        rows.remove(at: index)
        rows.insert(row, at: index + offset)
    }

    func layout(
        compact: Bool, offered: [PublicTimeline], metadata: ServerNavigation?, signedIn: Bool,
        activeVoice: Bool = false
    ) -> NavigationLayout {
        var bar: [TopLevelDestination] = []
        var menu: [TopLevelDestination] = []
        var belowDivider = false
        for row in rows {
            guard case .place(let place) = row else {
                belowDivider = true
                continue
            }
            if place == .settings && !signedIn { continue }
            if let timeline = place.publicTimeline, !offered.contains(timeline) { continue }
            if place == .voice && !activeVoice && metadata?.voiceEnabled == false { continue }
            if place == .funding && metadata?.funding == nil { continue }
            if place == .supporters && metadata?.offersSupporters(signedIn: signedIn) != true { continue }
            if belowDivider || (compact && bar.count >= 4) {
                menu.append(place)
            } else {
                bar.append(place)
            }
        }
        return NavigationLayout(bar: bar, menu: menu)
    }
}

struct NavigationLayout: Equatable, Sendable {
    let bar: [TopLevelDestination]
    let menu: [TopLevelDestination]

    var first: TopLevelDestination { bar.first ?? menu.first ?? .home }
    var firstTab: RootSelection { bar.first.map(RootSelection.destination) ?? .overflowList }
    func contains(_ place: TopLevelDestination) -> Bool { bar.contains(place) || menu.contains(place) }
}

/// One instance per ReaderSession so windows see local changes immediately. This preference holds only destination IDs.
@Observable final class NavigationPreferences {
    @ObservationIgnored private let defaults: UserDefaults
    private var overrides: [String: [String]]
    private static let key = "navigation.orders"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        overrides = defaults.dictionary(forKey: Self.key) as? [String: [String]] ?? [:]
    }

    func order(in context: ReaderContext?, server: ServerNavigation?) -> NavigationOrder {
        guard let context, context.isSignedIn, let raw = overrides[context.key] else {
            return NavigationOrder(server: server)
        }
        return NavigationOrder(
            rows: raw.compactMap { id in
                if id.isEmpty { return .divider }
                return TopLevelDestination(rawValue: id).map(NavigationOrder.Row.place)
            })
    }

    func customized(_ context: ReaderContext) -> Bool { overrides[context.key] != nil }

    func save(_ order: NavigationOrder?, in context: ReaderContext) {
        guard context.isSignedIn else { return }
        overrides[context.key] = order?.rows.map { row in
            switch row {
            case .divider: ""
            case .place(let destination): destination.rawValue
            }
        }
        defaults.set(overrides, forKey: Self.key)
    }
}

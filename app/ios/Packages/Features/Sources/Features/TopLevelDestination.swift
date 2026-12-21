import Domain
import SwiftUI

/// A top-level destination. Raw values are stable identifiers in saved scene state.
///
/// The server-provided timelines are the local and the federated one; a server shows only those it offers.
public enum TopLevelDestination: String, CaseIterable, Hashable, Sendable, Codable {
    case home
    case localTimeline
    case federatedTimeline
    case notifications
    case search
    case directMessages
    case profile
    case bookmarks
    case events, voice
    case settings
    case favourites, lists, announcements, supporters, funding

    var title: LocalizedStringKey {
        switch self {
        case .home: "Home"
        case .localTimeline: "Local"
        case .federatedTimeline: "Federated"
        case .notifications: "Notifications"
        case .search: "Search"
        case .directMessages: "Messages"
        case .profile: "Profile"
        case .bookmarks: "Bookmarks"
        case .events: "Events"
        case .voice: "Voice Chat"
        case .settings: "Account Settings"
        case .favourites: "Favourites"
        case .lists: "Lists"
        case .announcements: "Announcements"
        case .supporters: "Supporters"
        case .funding: "Funding"
        }
    }

    /// Short visual titles leave space for the sidebar icon and badge at accessibility sizes.
    /// Navigation titles and assistive technologies use the full title.
    var sidebarTitle: LocalizedStringKey {
        switch self {
        case .home, .localTimeline: title
        case .federatedTimeline: "World"
        case .notifications: "Alerts"
        case .search: "Find"
        case .directMessages: "DMs"
        case .profile: "Me"
        case .bookmarks: "Saved"
        case .events: "Events"
        case .voice: "Voice"
        case .settings: "Settings"
        case .favourites: "Stars"
        case .lists: "Lists"
        case .announcements: "News"
        case .supporters: "Fans"
        case .funding: "Funds"
        }
    }

    var systemImage: String {
        switch self {
        case .home: "house"
        case .localTimeline: "person.2"
        case .federatedTimeline: "globe"
        case .notifications: "bell"
        case .search: "magnifyingglass"
        case .directMessages: "envelope"
        case .profile: "person.crop.circle"
        case .bookmarks: "bookmark"
        case .events: "calendar"
        case .voice: "headphones"
        case .settings: "gearshape"
        case .favourites: "star"
        case .lists: "list.bullet"
        case .announcements: "megaphone"
        case .supporters: "heart"
        case .funding: "chart.bar"
        }
    }

    /// The destination of the server-provided timeline `timeline`.
    init(publicTimeline timeline: PublicTimeline) {
        switch timeline {
        case .home: self = .home
        case .local: self = .localTimeline
        case .federated: self = .federatedTimeline
        }
    }

    /// The server-provided timeline the destination shows, if it is one.
    var publicTimeline: PublicTimeline? {
        switch self {
        case .localTimeline: .local
        case .federatedTimeline: .federated
        default: nil
        }
    }
}

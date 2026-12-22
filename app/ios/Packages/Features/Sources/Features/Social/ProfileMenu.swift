import Domain
import Foundation

/// What the menu of a profile offers.
nonisolated enum ProfileChoice: Hashable {
    case note, lists
    case boosts(Bool)
    case change(RelationshipAction)
    case removeFollower, mute
    case muteServer(String)
    case block, report
}

/// The items of the menu of someone else's profile, from what they depend on alone.
struct ProfileMenu {
    let relationship: Relationship
    /// The server of the account, when the reader may mute it.
    let server: String?
    /// Whether a follow is still on its way.
    let pending: Bool

    typealias Item = ActionMenuItem<ProfileChoice>

    var groups: [[Item]] { [following, limits] }

    private var following: [Item] {
        var items = [Item(choice: .note, title: String(localized: "Private Note"), symbol: "note.text")]
        if relationship.following {
            items.append(
                Item(choice: .lists, title: String(localized: "Manage Lists"), symbol: "list.bullet", enabled: !pending)
            )
            items.append(
                Item(
                    choice: .boosts(!relationship.showBoosts),
                    title: relationship.showBoosts
                        ? String(localized: "Hide Boosts") : String(localized: "Show Boosts"),
                    enabled: !pending))
        }
        if relationship.subscribed {
            items.append(
                Item(
                    choice: .change(.unsubscribe), title: String(localized: "Stop Post Notifications"),
                    symbol: "bell.slash"))
        } else if !relationship.blocking {
            items.append(
                Item(choice: .change(.subscribe), title: String(localized: "Notify Me of New Posts"), symbol: "bell"))
        }
        return items
    }

    private var limits: [Item] {
        var items: [Item] = []
        if relationship.followsYou {
            items.append(
                Item(
                    choice: .removeFollower, title: String(localized: "Remove Follower"),
                    symbol: "person.badge.minus", destructive: true))
        }
        if relationship.muting {
            items.append(Item(choice: .change(.unmute), title: String(localized: "Unmute"), symbol: "speaker.wave.2"))
        } else {
            items.append(Item(choice: .mute, title: String(localized: "Mute"), symbol: "speaker.slash"))
        }
        if let server {
            items.append(
                Item(choice: .muteServer(server), title: String(localized: "Mute Server"), symbol: "speaker.slash"))
        }
        if relationship.blocking {
            items.append(
                Item(
                    choice: .change(.unblock), title: String(localized: "Unblock"),
                    symbol: "person.crop.circle.badge.checkmark"))
        } else {
            items.append(
                Item(
                    choice: .block, title: String(localized: "Block"), symbol: "nosign", destructive: true,
                    enabled: !pending))
        }
        items.append(Item(choice: .report, title: String(localized: "Report"), symbol: "flag"))
        return items
    }
}

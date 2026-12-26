import Domain
import Foundation

/// What the menu of a post offers. The screen of the post does it.
nonisolated enum PostChoice: Hashable {
    case quote
    case bookmark(Bool)
    case profile, share, copyLink, original
    case board(String)
    case unreact, reactions
    case muteThread(Bool)
    case translation, history, policy
    case pin(Bool)
    case quotes
    case quoted(String)
    case editArticle, edit, redraft, delete
    case muteAuthor
    case muteServer(String)
    case blockAuthor, report
}

/// The items of a post's menu, from what they depend on alone: a new count changes none of them.
struct PostMenu {
    let post: Post
    let author: Account
    let viewerID: String
    let contentVisible: Bool
    /// Whether the reader writes posts here.
    let writes: Bool
    /// Whether an action on the post is still on its way.
    let pending: Bool
    let mutesServers: Bool

    typealias Item = ActionMenuItem<PostChoice>

    private var own: Bool { author.id == viewerID }

    var groups: [[Item]] { [answers, links, details, own ? editing : moderation] }

    private var answers: [Item] {
        var items: [Item] = []
        if writes, post.canQuote(by: viewerID) {
            items.append(
                Item(
                    choice: .quote, title: String(localized: "Quote Post"), symbol: "quote.opening",
                    identifier: "quote-\(post.id)"))
        }
        if post.eventID == nil {
            let saved = post.actions?.bookmarked == true
            items.append(
                Item(
                    choice: .bookmark(!saved),
                    title: saved ? String(localized: "Remove Bookmark") : String(localized: "Bookmark"),
                    symbol: saved ? "bookmark.fill" : "bookmark"))
        }
        items.append(Item(choice: .profile, title: String(localized: "View Profile"), symbol: "person.crop.circle"))
        return items
    }

    private var links: [Item] {
        guard contentVisible, let url = post.url, ["https", "http"].contains(url.scheme?.lowercased() ?? "") else {
            return []
        }
        return [
            Item(choice: .share, title: String(localized: "Share"), symbol: "square.and.arrow.up", link: url),
            Item(choice: .copyLink, title: String(localized: "Copy Link"), symbol: "doc.on.doc"),
            Item(choice: .original, title: String(localized: "Open Original"), symbol: "safari"),
        ]
    }

    private var details: [Item] {
        var items: [Item] = []
        if post.actions?.reaction != nil {
            items.append(
                Item(
                    choice: .unreact, title: String(localized: "Remove Reaction"), destructive: true,
                    enabled: !pending))
        }
        items.append(Item(choice: .reactions, title: String(localized: "Reactions"), symbol: "person.2"))
        if post.actions?.muted == true {
            items.append(Item(choice: .muteThread(false), title: String(localized: "Unmute Thread"), symbol: "bell"))
        } else {
            items.append(Item(choice: .muteThread(true), title: String(localized: "Mute Thread"), symbol: "bell.slash"))
        }
        if contentVisible {
            items.append(Item(choice: .translation, title: String(localized: "Translate"), symbol: "translate"))
            if post.isEdited {
                items.append(
                    Item(
                        choice: .history, title: String(localized: "Edit History"),
                        symbol: "clock.arrow.circlepath"))
            }
        }
        if let event = post.eventID {
            items.append(Item(choice: .board(event), title: String(localized: "Event Board"), symbol: "calendar"))
            return items
        }
        if own {
            if post.actions?.rules != nil {
                items.append(
                    Item(
                        choice: .policy, title: String(localized: "Interaction Settings"),
                        symbol: "person.2.badge.gearshape"))
            }
            if post.actions?.pinned == true {
                items.append(
                    Item(choice: .pin(false), title: String(localized: "Unpin from Profile"), symbol: "pin.slash"))
            } else if post.visibility != .direct {
                items.append(Item(choice: .pin(true), title: String(localized: "Pin to Profile"), symbol: "pin"))
            }
            items.append(Item(choice: .quotes, title: String(localized: "Quotes"), symbol: "quote.bubble"))
        }
        if contentVisible, post.quote == nil, let id = post.actions?.quotedPostID {
            let item =
                switch post.actions?.quoteState {
                case "muted_account":
                    Item(choice: .quoted(id), title: String(localized: "View Quoted Post from Muted Account"))
                case "blocked_domain":
                    Item(choice: .quoted(id), title: String(localized: "View Quoted Post from Muted Domain"))
                default:
                    Item(choice: .quoted(id), title: String(localized: "View Quoted Post"), symbol: "text.quote")
                }
            items.append(item)
        }
        return items
    }

    private var editing: [Item] {
        var items: [Item] = []
        let shown = post.omittedMediaCount == 0 && post.unshownParts?.contains(.article) != true
        if post.article != nil {
            if writes {
                items.append(Item(choice: .editArticle, title: String(localized: "Edit Article"), symbol: "pencil"))
            }
        } else if post.poll == nil && shown {
            items.append(Item(choice: .edit, title: String(localized: "Edit Post"), symbol: "pencil"))
        }
        if writes && shown {
            items.append(
                Item(
                    choice: .redraft, title: String(localized: "Delete and Redraft"), symbol: "arrow.uturn.backward",
                    destructive: true))
        }
        items.append(
            Item(choice: .delete, title: String(localized: "Delete Post"), symbol: "trash", destructive: true))
        return items
    }

    private var moderation: [Item] {
        var items = [Item(choice: .muteAuthor, title: String(localized: "Mute Author"), symbol: "speaker.slash")]
        if mutesServers, let server = author.server {
            items.append(
                Item(choice: .muteServer(server), title: String(localized: "Mute Server"), symbol: "speaker.slash"))
        }
        items.append(
            Item(choice: .blockAuthor, title: String(localized: "Block Author"), symbol: "nosign", destructive: true))
        items.append(Item(choice: .report, title: String(localized: "Report Post"), symbol: "flag"))
        return items
    }
}

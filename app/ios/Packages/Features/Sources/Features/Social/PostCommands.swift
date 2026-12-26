import Domain
import SwiftUI
import UIKit

/// What a signed-in reader does with a post and how each action stands. The row of actions, the actions behind a
/// compact row and VoiceOver all ask here, always about the original post.
struct PostCommands {
    let model: SocialModel
    let presenter: PostPresenter
    let item: TimelineItem
    /// Opens a post from the row, which keeps its place in the list.
    let open: (String) -> Void
    let contentVisible: Bool
    /// Where the reader writes posts as the account of the model, or nil where nobody writes.
    let writer: Posting?
    let openSocial: OpenSocial?
    let openURL: OpenURLAction

    init(
        model: SocialModel, presenter: PostPresenter, item: TimelineItem, open: @escaping (String) -> Void,
        contentVisible: Bool, posting: Posting?, openSocial: OpenSocial?, openURL: OpenURLAction
    ) {
        self.model = model
        self.presenter = presenter
        self.item = item
        self.open = open
        self.contentVisible = contentVisible
        writer = posting.flatMap { $0.account.context == model.account.context ? $0 : nil }
        self.openSocial = openSocial
        self.openURL = openURL
    }

    var work: PostWork { presenter.work(on: item.post.id) }
    var worker: PostWorker { PostWorker(model: model, item: item, work: work) }
    var post: Post { worker.post }
    var updating: Bool { work.updating }
    var pending: PendingSocialItem? { model.pending(.favourite(post, enabled: true)) }
    var favourite: Bool { pending?.enabled ?? (post.actions?.favourited == true) }
    var boosted: Bool { post.actions?.boosted == true || post.actions?.pendingBoost == true }
    var bookmarked: Bool { post.actions?.bookmarked == true }
    var reacted: Bool { post.actions?.reaction != nil }
    var mayReply: Bool {
        writer != nil && post.actions?.allowsReply != false && post.unshownParts?.contains(.eventBoard) != true
    }
    var mayBoost: Bool { boosted || post.canBoost(by: model.account.accountID) }

    /// The menu of the post, which "More" opens.
    var menu: [[PostMenu.Item]] {
        PostMenu(
            post: post, author: item.author, viewerID: model.account.accountID, contentVisible: contentVisible,
            writes: writer != nil, pending: pending != nil, mutesServers: model.mutesServers
        ).groups
    }

    func reply() { writer?.open(item, false) }

    func toggleBoost() { worker.act(boosted ? .unboost : .boost) }

    func toggleFavourite() {
        let post = post
        let enabled = !favourite
        worker.perform { try await model.favourite(post, enabled: enabled) }
    }

    func react() { ask(.react) }

    /// Does what the reader chose in the menu. The menu itself shares a link.
    func choose(_ choice: PostChoice) {
        switch choice {
        case .quote: writer?.openQuote(item)
        case .bookmark(let on): worker.act(on ? .bookmark : .unbookmark)
        case .profile: openSocial?.open(.profile(item.author.id))
        case .board(let event): openSocial?.open(.eventPart(event, .board))
        case .share: break
        case .copyLink: UIPasteboard.general.url = post.url
        case .original: if let url = post.url { openURL(url) }
        case .unreact: worker.act(.unreact)
        case .reactions: ask(.details(.reactions))
        case .muteThread(let on): worker.act(on ? .muteThread : .unmuteThread)
        case .translation: ask(.details(.translation))
        case .history: ask(.details(.history))
        case .policy: ask(.details(.policy))
        case .pin(let on): worker.act(on ? .pin : .unpin)
        case .quotes: ask(.details(.quotes))
        case .quoted(let id): open(id)
        case .editArticle:
            let post = post
            worker.perform { writer?.present(try await model.client.articleSource(post)) }
        case .edit: ask(.edit)
        case .redraft: ask(.redraft)
        case .delete: ask(.delete)
        case .muteAuthor: ask(.muteAuthor)
        case .muteServer(let server): ask(.muteServer(server))
        case .blockAuthor: ask(.blockAuthor)
        case .report: ask(.report)
        }
    }

    private func ask(_ kind: PostPresenter.Request.Kind) { presenter.present(kind, for: item, open: open) }
}

/// One of the actions that a compact row keeps behind its edges.
nonisolated struct PostSwipeAction: Identifiable, Equatable, Sendable {
    enum Kind: String, CaseIterable, Sendable {
        case reply, boost, favourite, react
        case quote, bookmark, share, more
    }

    let kind: Kind
    /// What VoiceOver calls it, which says what a tap does now.
    let title: String
    let symbol: String
    /// Whether the reader did it to the post.
    var active = false
    /// Whether the post allows it. One that it does not keeps its place, dimmed.
    var allowed = true
    /// Whether it can be done now: nothing else is on its way.
    var enabled = true

    var id: Kind { kind }
    /// Whether a tap does something.
    var available: Bool { allowed && enabled }
}

/// What a compact row says beside its time about what the reader did with the post.
nonisolated enum PostMark: String, CaseIterable, Sendable {
    case boosted, favourited, bookmarked, reacted

    var symbol: String {
        switch self {
        case .boosted: "arrow.2.squarepath"
        case .favourited: "star.fill"
        case .bookmarked: "bookmark.fill"
        case .reacted: "face.smiling.inverse"
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .boosted: "Boosted"
        case .favourited: "Favourited"
        case .bookmarked: "Bookmarked"
        case .reacted: "Reacted"
        }
    }
}

extension PostCommands {
    /// What a swipe to the left uncovers behind the trailing edge, in reading order: the buttons of the row of
    /// actions.
    var trailingActions: [PostSwipeAction] {
        let free = !updating
        return [
            PostSwipeAction(
                kind: .reply, title: String(localized: "Reply"), symbol: "arrowshape.turn.up.left", allowed: mayReply,
                enabled: free),
            PostSwipeAction(
                kind: .boost, title: boosted ? String(localized: "Undo Boost") : String(localized: "Boost"),
                symbol: "arrow.2.squarepath", active: boosted, allowed: mayBoost, enabled: free),
            PostSwipeAction(
                kind: .favourite,
                title: favourite ? String(localized: "Remove Favourite") : String(localized: "Favourite"),
                symbol: favourite ? "star.fill" : "star", active: favourite, enabled: free && pending == nil),
            PostSwipeAction(
                kind: .react, title: String(localized: "React"), symbol: "face.smiling", active: reacted,
                enabled: free && pending == nil),
        ]
    }

    /// What a swipe to the right uncovers behind the leading edge, in reading order: three items of the menu, as the
    /// menu has them now, and the menu.
    var leadingActions: [PostSwipeAction] {
        let free = !updating
        let quote = item(.quote)
        let bookmark = menuItems.first { if case .bookmark = $0.choice { true } else { false } }
        let share = item(.share)
        return [
            PostSwipeAction(
                kind: .quote, title: quote?.title ?? String(localized: "Quote Post"),
                symbol: quote?.symbol ?? "quote.opening", allowed: quote != nil,
                enabled: free && quote?.enabled != false
            ),
            PostSwipeAction(
                kind: .bookmark, title: bookmark?.title ?? String(localized: "Bookmark"),
                symbol: bookmark?.symbol ?? "bookmark", active: bookmarked, allowed: bookmark != nil,
                enabled: free && bookmark?.enabled != false),
            PostSwipeAction(
                kind: .share, title: share?.title ?? String(localized: "Share"),
                symbol: share?.symbol ?? "square.and.arrow.up", allowed: share?.link != nil,
                enabled: free && share?.enabled != false),
            PostSwipeAction(
                kind: .more, title: String(localized: "More Actions"), symbol: "ellipsis", enabled: free),
        ]
    }

    /// The link that "Share" shares, as the menu shares it.
    var shareLink: URL? { item(.share)?.link }

    /// Does one of the actions behind the edges. Sharing and the menu open from a place on the screen, which the row
    /// gives them.
    func perform(_ kind: PostSwipeAction.Kind) {
        switch kind {
        case .reply: reply()
        case .boost: toggleBoost()
        case .favourite: toggleFavourite()
        case .react: react()
        case .quote: choose(.quote)
        case .bookmark: choose(.bookmark(!bookmarked))
        case .share, .more: break
        }
    }

    /// What the reader did with the post, as the row of actions would show it now.
    var marks: [PostMark] {
        var marks: [PostMark] = []
        if boosted { marks.append(.boosted) }
        if favourite { marks.append(.favourited) }
        if bookmarked { marks.append(.bookmarked) }
        if reacted { marks.append(.reacted) }
        return marks
    }

    private var menuItems: [PostMenu.Item] { Array(menu.joined()) }

    private func item(_ choice: PostChoice) -> PostMenu.Item? { menuItems.first { $0.choice == choice } }
}

/// The same post with the same reader has the same commands: their closures do the same each time a row is made.
extension PostCommands: Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.item == other.item && one.contentVisible == other.contentVisible && one.model === other.model
            && one.presenter === other.presenter && one.writer === other.writer
    }
}

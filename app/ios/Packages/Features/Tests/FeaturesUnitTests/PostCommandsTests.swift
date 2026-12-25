import Domain
import Foundation
import SwiftUI
import Testing

@testable import Features

/// What the reader does with a compact post (#246): the actions behind its edges, which VoiceOver has as actions of
/// the post, the menu, and the marks beside its time. The post is a boost, so the row is not named as its post is.
@MainActor
struct PostCommandsTests {
    private let service = StubSocial()
    private let presenter = PostPresenter()
    private let composer = Composer()
    private let author = StubSocial.person("author")

    /// What the composer was opened with.
    private final class Composer {
        var opened: [(draft: PostDraft, source: TimelineItem?)] = []
        var links: [URL] = []
        var posts: [String] = []
    }

    private var post: Post {
        var post = Post(
            id: "p", accountID: "author", url: URL(string: "https://example.org/@author/p"),
            createdAt: Date(timeIntervalSince1970: 0), content: [])
        post.actions = PostActions(
            favourited: false, boosted: false, bookmarked: false, allowsBoost: true, allowsReply: true, mentions: [:])
        post.actions?.allowsQuote = true
        return post
    }

    private func changed(_ change: (inout Post) -> Void) -> Post {
        var post = post
        change(&post)
        return post
    }

    private func row(
        _ post: Post, model: SocialModel, contentVisible: Bool = true, writes: Bool = true
    ) -> PostCommands {
        let composer = composer
        let posting = Posting(
            account: StubSocial.account, outbox: RecordingOutbox(), share: { _ in }, browse: {},
            presentWithSource: { composer.opened.append(($0, $1)) })
        return PostCommands(
            model: model, presenter: presenter, item: TimelineItem(id: "boost-of-p", post: post, author: author),
            open: { composer.posts.append($0) }, contentVisible: contentVisible, posting: writes ? posting : nil,
            openSocial: nil,
            openURL: OpenURLAction {
                composer.links.append($0)
                return .handled
            })
    }

    /// The post as the server has it after `action`.
    private static func answer(_ post: Post, _ action: PostAction) -> Post {
        var post = post
        switch action {
        case .boost: post.actions?.boosted = true
        case .unboost: post.actions?.boosted = false
        case .bookmark: post.actions?.bookmarked = true
        case .unbookmark: post.actions?.bookmarked = false
        case .favourite: post.actions?.favourited = true
        case .unfavourite: post.actions?.favourited = false
        default: break
        }
        return post
    }

    /// Waits for the server to have answered `count` actions on the post.
    private func answered(_ count: Int) async -> Bool {
        await eventually { service.postActions.count == count && !presenter.work(on: "p").updating }
    }

    // MARK: What a swipe reveals

    @Test func aSwipeToTheLeftRevealsReplyBoostFavouriteAndReact() {
        let actions = row(post, model: service.model).trailingActions
        #expect(actions.map(\.kind) == [.reply, .boost, .favourite, .react])
        #expect(actions.map(\.title) == ["Reply", "Boost", "Favourite", "React"])
        #expect(actions.allSatisfy { $0.available && !$0.active && !$0.symbol.isEmpty })
    }

    @Test func aSwipeToTheRightRevealsQuoteBookmarkShareAndMore() {
        let actions = row(post, model: service.model).leadingActions
        #expect(actions.map(\.kind) == [.quote, .bookmark, .share, .more])
        #expect(actions.map(\.title) == ["Quote Post", "Bookmark", "Share", "More Actions"])
        #expect(actions.allSatisfy { $0.available && !$0.active && !$0.symbol.isEmpty })
    }

    @Test func theRevealedActionsShowWhatTheReaderDid() {
        let done = changed {
            $0.actions?.boosted = true
            $0.actions?.favourited = true
            $0.actions?.bookmarked = true
            $0.actions?.reaction = "👍"
        }
        let commands = row(done, model: service.model)
        let trailing = commands.trailingActions
        #expect(trailing.map(\.kind) == [.reply, .boost, .favourite, .react])
        #expect(trailing.map(\.active) == [false, true, true, true])
        #expect(trailing.map(\.title) == ["Reply", "Undo Boost", "Remove Favourite", "React"])
        let leading = commands.leadingActions
        #expect(leading.map(\.kind) == [.quote, .bookmark, .share, .more])
        #expect(leading.map(\.active) == [false, true, false, false])
        #expect(leading.map(\.title) == ["Quote Post", "Remove Bookmark", "Share", "More Actions"])
        #expect((trailing + leading).allSatisfy { $0.available })
    }

    // MARK: What the post does not allow

    /// The kinds of the actions of `commands` that the post does not allow, with every action still in its place.
    private func refused(_ commands: PostCommands) -> Set<PostSwipeAction.Kind> {
        #expect(commands.trailingActions.map(\.kind) == [.reply, .boost, .favourite, .react])
        #expect(commands.leadingActions.map(\.kind) == [.quote, .bookmark, .share, .more])
        let actions = commands.trailingActions + commands.leadingActions
        #expect(actions.allSatisfy { $0.available == ($0.allowed && $0.enabled) })
        return Set(actions.filter { !$0.allowed }.map(\.kind))
    }

    @Test func anActionThePostDoesNotAllowKeepsItsPlaceDimmed() {
        let model = service.model
        #expect(refused(row(post, model: model)).isEmpty)

        var actions = PostActions(
            favourited: false, boosted: false, bookmarked: false, allowsBoost: false, allowsReply: false,
            mentions: [:])
        actions.allowsQuote = false
        let closed = row(changed { $0.actions = actions }, model: model)
        #expect(refused(closed) == [.reply, .boost, .quote])
        #expect(!closed.mayReply)
        #expect(!closed.mayBoost)

        // The post of an event is not boosted, quoted or bookmarked.
        #expect(refused(row(changed { $0.eventID = "event" }, model: model)) == [.boost, .quote, .bookmark])
        // Nothing of a post without an address on the web, or behind a content warning, is shared.
        let local = row(changed { $0.url = nil }, model: model)
        #expect(refused(local) == [.share])
        #expect(local.shareLink == nil)
        let hidden = row(post, model: model, contentVisible: false)
        #expect(refused(hidden) == [.share])
        #expect(hidden.shareLink == nil)
    }

    @Test func aReaderWhoDoesNotWriteHereNeitherRepliesNorQuotes() {
        let reading = row(post, model: service.model, writes: false)
        #expect(refused(reading).contains(.quote))
        reading.perform(.reply)
        reading.perform(.quote)
        #expect(composer.opened.isEmpty)
    }

    @Test func aBoostThatIsOutCanBeUndoneWhereBoostingIsNotAllowed() {
        let boosted = changed {
            $0.actions = PostActions(
                favourited: false, boosted: true, bookmarked: false, allowsBoost: false, allowsReply: true,
                mentions: [:])
        }
        let commands = row(boosted, model: service.model)
        #expect(commands.mayBoost)
        #expect(commands.trailingActions[1].available)
        #expect(commands.trailingActions[1].title == "Undo Boost")
    }

    @Test func whileAnActionIsOnItsWayAnotherOneWaits() {
        let commands = row(post, model: service.model)
        presenter.work(on: "p").updating = true
        let boost = commands.trailingActions[1]
        let bookmark = commands.leadingActions[1]
        #expect(boost.allowed && !boost.enabled && !boost.available)
        #expect(bookmark.allowed && !bookmark.enabled && !bookmark.available)
        presenter.work(on: "p").updating = false
        #expect(commands.trailingActions[1].available)
        #expect(commands.leadingActions[1].available)
    }

    // MARK: What each action does

    @Test func replyOpensTheComposerOnAReplyToThePost() throws {
        let commands = row(post, model: service.model)
        commands.perform(.reply)
        try #require(composer.opened.count == 1)
        #expect(composer.opened[0].draft.replyTo == "p")
        #expect(composer.opened[0].draft.quoteID == nil)
        #expect(composer.opened[0].source == commands.item)
        #expect(service.postActions.isEmpty)
        #expect(presenter.request == nil)
    }

    @Test func boostBoostsThePostAndThenTakesTheBoostBack() async {
        service.changedPost = Self.answer
        let model = service.model
        row(post, model: model).perform(.boost)
        #expect(await answered(1))
        #expect(service.postActions == ["boost"])
        // The list still has the post as it was: the row is made again with it.
        let boosted = row(post, model: model)
        #expect(boosted.boosted)
        #expect(boosted.trailingActions[1].active)
        boosted.perform(.boost)
        #expect(await answered(2))
        #expect(service.postActions == ["boost", "unboost"])
        #expect(!row(post, model: model).boosted)
    }

    @Test func favouriteQueuesTheFavouriteAndThenItsRemoval() async {
        let outbox = QueueingOutbox()
        service.outbox = outbox
        let model = service.model
        let observing = Task { await model.observe() }
        defer { observing.cancel() }

        row(post, model: model).perform(.favourite)
        #expect(await eventually { outbox.queued.count == 1 && model.pending.count == 1 })
        #expect(outbox.queued.map(\.action) == [.favourite(post, enabled: true)])
        #expect(await eventually { row(post, model: model).favourite && !presenter.work(on: "p").updating })
        row(post, model: model).perform(.favourite)
        #expect(await eventually { outbox.queued.count == 2 })
        #expect(outbox.queued.map(\.action).last == .favourite(post, enabled: false))
        #expect(service.postActions.isEmpty)
    }

    @Test func favouriteRemovesTheFavouriteOfAFavouritedPost() async {
        let outbox = QueueingOutbox()
        service.outbox = outbox
        let favourited = changed { $0.actions?.favourited = true }
        row(favourited, model: service.model).perform(.favourite)
        #expect(await eventually { outbox.queued.count == 1 })
        #expect(outbox.queued.map(\.action) == [.favourite(favourited, enabled: false)])
    }

    @Test func reactAsksForTheReaction() {
        let commands = row(post, model: service.model)
        commands.perform(.react)
        #expect(presenter.request?.kind == .react)
        #expect(presenter.request?.item == commands.item)
        #expect(presenter.open(asSheet: true) != nil)
        #expect(service.postActions.isEmpty)
    }

    @Test func quoteOpensTheComposerOnAQuoteOfThePost() throws {
        let commands = row(post, model: service.model)
        commands.perform(.quote)
        try #require(composer.opened.count == 1)
        #expect(composer.opened[0].draft.quoteID == "p")
        #expect(composer.opened[0].draft.replyTo == nil)
        #expect(composer.opened[0].source == commands.item)
    }

    @Test func bookmarkKeepsThePostAndThenLetsItGo() async {
        service.changedPost = Self.answer
        let model = service.model
        row(post, model: model).perform(.bookmark)
        #expect(await answered(1))
        #expect(service.postActions == ["bookmark"])
        let kept = row(post, model: model)
        #expect(kept.bookmarked)
        #expect(kept.leadingActions[1].active)
        #expect(kept.leadingActions[1].title == "Remove Bookmark")
        kept.perform(.bookmark)
        #expect(await answered(2))
        #expect(service.postActions == ["bookmark", "unbookmark"])
        #expect(!row(post, model: model).bookmarked)
    }

    /// Share and More need a place on the screen, which the row has.
    @Test func shareSharesTheLinkOfTheMenuAndMoreOpensTheMenuOfTheRowOfActions() async {
        let commands = row(post, model: service.model)
        commands.perform(.share)
        commands.perform(.more)
        await Task.yield()
        #expect(composer.opened.isEmpty && composer.links.isEmpty && composer.posts.isEmpty)
        #expect(presenter.request == nil)
        #expect(service.postActions.isEmpty)

        let menu = PostMenu(
            post: post, author: author, viewerID: StubSocial.account.accountID, contentVisible: true, writes: true,
            pending: false, mutesServers: false
        ).groups
        #expect(commands.menu == menu)
        let share = menu.joined().first { $0.choice == .share }
        #expect(share?.link == post.url)
        #expect(commands.shareLink == post.url)
    }

    @Test func anItemOfTheMenuDoesWhatItDoesInTheRowOfActions() async {
        let model = service.model
        let commands = row(post, model: model)
        commands.choose(.translation)
        #expect(presenter.request?.kind == .details(.translation))
        commands.choose(.report)
        #expect(presenter.request?.kind == .report)
        #expect(presenter.request?.item == commands.item)
        commands.choose(.original)
        #expect(composer.links.map(\.absoluteString) == ["https://example.org/@author/p"])
        commands.choose(.quoted("q"))
        #expect(composer.posts == ["q"])
        commands.choose(.muteThread(true))
        #expect(await answered(1))
        #expect(service.postActions == ["muteThread"])
    }

    // MARK: The marks beside the time

    @Test func aPostTheReaderDidNothingWithHasNoMark() {
        #expect(row(post, model: service.model).marks.isEmpty)
        // What others did with it is no mark either.
        let counted = changed { $0.counts = PostCounts(replies: 3, boosts: 4, favourites: 5) }
        #expect(row(counted, model: service.model).marks.isEmpty)
    }

    @Test func thereIsAMarkForEachThingTheReaderDid() {
        let model = service.model
        #expect(row(changed { $0.actions?.boosted = true }, model: model).marks == [.boosted])
        #expect(row(changed { $0.actions?.favourited = true }, model: model).marks == [.favourited])
        #expect(row(changed { $0.actions?.bookmarked = true }, model: model).marks == [.bookmarked])
        #expect(row(changed { $0.actions?.reaction = "👍" }, model: model).marks == [.reacted])
        let all = changed {
            $0.actions?.boosted = true
            $0.actions?.favourited = true
            $0.actions?.bookmarked = true
            $0.actions?.reaction = "👍"
        }
        let marks = row(all, model: model).marks
        #expect(marks.count == 4)
        #expect(Set(marks) == Set(PostMark.allCases))
        #expect(Set(PostMark.allCases.map(\.symbol)).count == 4)
        #expect(
            Set(PostMark.allCases.map { String(localized: $0.title) })
                == ["Boosted", "Favourited", "Bookmarked", "Reacted"])
    }

    /// The list has no newer post yet: the row is made again with the one it had.
    @Test func theMarksFollowABoostAndABookmarkAtOnce() async {
        service.changedPost = Self.answer
        let model = service.model
        row(post, model: model).perform(.boost)
        #expect(await answered(1))
        #expect(row(post, model: model).marks == [.boosted])
        row(post, model: model).perform(.bookmark)
        #expect(await answered(2))
        #expect(Set(row(post, model: model).marks) == [.boosted, .bookmarked])
        row(post, model: model).perform(.boost)
        #expect(await answered(3))
        #expect(row(post, model: model).marks == [.bookmarked])
        row(post, model: model).perform(.bookmark)
        #expect(await answered(4))
        #expect(row(post, model: model).marks.isEmpty)
    }

    @Test func theMarkFollowsAFavouriteBeforeTheServerHasIt() async {
        let outbox = QueueingOutbox()
        service.outbox = outbox
        let model = service.model
        let observing = Task { await model.observe() }
        defer { observing.cancel() }

        row(post, model: model).perform(.favourite)
        #expect(await eventually { row(post, model: model).marks == [.favourited] })
        #expect(row(post, model: model).trailingActions[2].active)
        #expect(await eventually { !presenter.work(on: "p").updating })
        row(post, model: model).perform(.favourite)
        #expect(await eventually { row(post, model: model).marks.isEmpty })
        #expect(!row(post, model: model).trailingActions[2].active)
    }

    // MARK: VoiceOver

    /// The names of the actions that VoiceOver has on the post: those it allows and that are not on their way.
    private func spoken(_ commands: PostCommands) -> [String] {
        (commands.trailingActions + commands.leadingActions).filter(\.available).map(\.title)
    }

    @Test func voiceOverHasTheEightActionsByTheirNames() {
        let model = service.model
        #expect(Set(PostSwipeAction.Kind.allCases).count == 8)
        #expect(
            spoken(row(post, model: model))
                == ["Reply", "Boost", "Favourite", "React", "Quote Post", "Bookmark", "Share", "More Actions"])
        let done = changed {
            $0.actions?.boosted = true
            $0.actions?.favourited = true
            $0.actions?.bookmarked = true
        }
        #expect(
            spoken(row(done, model: model)) == [
                "Reply", "Undo Boost", "Remove Favourite", "React", "Quote Post", "Remove Bookmark", "Share",
                "More Actions",
            ])
    }

    @Test func voiceOverHasNoActionThatThePostDoesNotAllowOrThatWaits() {
        let model = service.model
        let closed = changed {
            $0.actions = PostActions(
                favourited: false, boosted: false, bookmarked: false, allowsBoost: false, allowsReply: false,
                mentions: [:])
            $0.url = nil
        }
        #expect(spoken(row(closed, model: model)) == ["Favourite", "React", "Bookmark", "More Actions"])
        presenter.work(on: "p").updating = true
        let waiting = spoken(row(post, model: model))
        #expect(!waiting.contains("Boost") && !waiting.contains("Bookmark"))
    }
}

/// Keeps the actions that wait for the server, and tells of them as the store does.
@MainActor
private final class QueueingOutbox: SocialOutbox {
    private(set) var queued: [PendingSocialItem] = []
    let (stream, items) = AsyncStream<[PendingSocialItem]>.makeStream()

    @MainActor func enqueue(_ action: PendingSocialAction) async throws {
        queued.append(PendingSocialItem(action: action))
        // The newest action on a post is the one that counts.
        items.yield(queued)
    }
    nonisolated func observe() -> AsyncStream<[PendingSocialItem]> { stream }
    @MainActor func retry(_ id: UUID) async throws {}
    @MainActor func discard(_ id: UUID) async throws {}
}

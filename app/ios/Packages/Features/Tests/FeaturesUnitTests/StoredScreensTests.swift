import Domain
import Foundation
import Testing

@testable import Features

/// The screens that read the store: a profile, an open conversation, the requests and the reports.
@MainActor
struct StoredScreensTests {
    private func profile(_ name: String) -> AccountProfile {
        var value = AccountProfile(
            account: StubSocial.person("p"), bio: [], followers: 1, following: 1, locked: false, sourceName: name,
            sourceBio: nil)
        value.editor = ProfileDraft()
        return value
    }

    @Test func anOlderReadDoesNotUndoAnEdit() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let gate = Gate()
        var reads = 0
        service.readProfile = {
            reads += 1
            if reads > 1 { return self.profile("New") }
            await gate.pass()
            return self.profile("Old")
        }
        let screen = ProfileModel(id: "p", model: service.model)
        let observing = Task { await screen.observe() }
        let loading = Task { await screen.load() }
        #expect(await eventually { gate.waiting == 1 })
        await screen.edited(profile("New"))
        #expect(await eventually { screen.profile?.sourceName == "New" })

        gate.open()
        await loading.value
        #expect(reads == 2)
        #expect(screen.profile?.sourceName == "New")
        #expect(screen.profile?.editor != nil)
        #expect(feeds.values(.profile, as: AccountProfile.self).map(\.sourceName) == ["New"])
        observing.cancel()
    }

    @Test func anEditInAnotherWindowIsNotUndoneEither() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        try? await feeds.save([SocialRecord(id: "p", value: profile("Old"))], as: .profile, replacing: false)
        let gate = Gate()
        var reads = 0
        service.readProfile = {
            reads += 1
            if reads > 1 { return self.profile("New") }
            await gate.pass()
            return self.profile("Old")
        }
        let screen = ProfileModel(id: "p", model: service.model)
        let observing = Task { await screen.observe() }
        #expect(await eventually { screen.profile?.sourceName == "Old" })
        let loading = Task { await screen.load() }
        #expect(await eventually { gate.waiting == 1 })
        try? await feeds.save([SocialRecord(id: "p", value: profile("New"))], as: .profile, replacing: false)
        #expect(await eventually { screen.profile?.sourceName == "New" })
        gate.open()
        await loading.value
        #expect(feeds.values(.profile, as: AccountProfile.self).map(\.sourceName) == ["New"])
        #expect(screen.profile?.sourceName == "New")
        observing.cancel()
    }

    // MARK: Conversations

    private func conversation(_ message: String, at time: TimeInterval, unread: Bool) -> Conversation {
        let post = Post(id: message, accountID: "p", createdAt: Date(timeIntervalSince1970: time), content: [])
        return Conversation(
            id: "c", accounts: [], latest: TimelineItem(id: message, post: post, author: StubSocial.person("p")),
            unread: unread)
    }

    @Test func aMessageOfAnotherBranchBringsItsThread() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        feeds.conversations = SocialPage(entries: [.conversation(conversation("1", at: 1, unread: false))])
        let screen = ConversationModel(id: "c", social: service.model) { _, message in message.id == "2" }
        let following = Task { await screen.follow() }
        #expect(await eventually { screen.postID == "1" })

        feeds.conversations = SocialPage(entries: [.conversation(conversation("2", at: 2, unread: false))])
        for _ in 0..<50 { await Task.yield() }
        #expect(screen.postID == "1", "the thread shown takes the message")
        feeds.conversations = SocialPage(entries: [.conversation(conversation("3", at: 3, unread: false))])
        #expect(await eventually { screen.postID == "3" })
        feeds.conversations = SocialPage(entries: [.conversation(conversation("1", at: 1, unread: false))])
        for _ in 0..<50 { await Task.yield() }
        #expect(screen.postID == "3", "an older message does not take its place")
        following.cancel()
    }

    @Test func aMessageThatArrivesInTheOpenConversationIsMarkedRead() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let gate = Gate()
        feeds.conversations = SocialPage(entries: [.conversation(conversation("1", at: 1, unread: true))])
        feeds.read = {
            await gate.pass()
            return self.conversation("1", at: 1, unread: false)
        }
        let screen = ConversationModel(id: "c", social: service.model) { _, _ in true }
        let following = Task { await screen.follow() }
        #expect(await eventually { feeds.reads == 1 })
        // The same unread message again asks for nothing more. A newer one does, after the request on its way.
        feeds.conversations = SocialPage(entries: [.conversation(conversation("1", at: 1, unread: true))])
        feeds.conversations = SocialPage(entries: [.conversation(conversation("2", at: 2, unread: true))])
        for _ in 0..<50 { await Task.yield() }
        #expect(feeds.reads == 1)
        gate.open()
        #expect(await eventually { feeds.reads == 2 })
        for _ in 0..<50 { await Task.yield() }
        feeds.conversations = SocialPage(entries: [.conversation(conversation("3", at: 3, unread: true))])
        #expect(await eventually { feeds.reads == 3 })
        following.cancel()
        await following.value

        // Nobody reads what arrives while the screen is away.
        feeds.conversations = SocialPage(entries: [.conversation(conversation("4", at: 4, unread: true))])
        for _ in 0..<50 { await Task.yield() }
        #expect(feeds.reads == 3)
    }

    @Test func aConversationThatCannotBeReadSaysSoAndCanBeTriedAgain() async {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let screen = ConversationModel(id: "c", social: service.model) { _, _ in false }
        let following = Task { await screen.follow() }
        #expect(await eventually { screen.error != nil })
        feeds.read = { self.conversation("1", at: 1, unread: false) }
        await screen.retry()
        #expect(screen.error == nil && screen.postID == "1")
        following.cancel()
    }

    // MARK: Requests and reports

    @Test func aRequestIsStoredWithoutThePostAndLeavesWithItsAnswer() async throws {
        let service = StubSocial()
        let feeds = StubFeeds()
        service.feeds = feeds
        let model = service.model
        let post = Post(id: "post", accountID: "p", createdAt: .now, content: [])
        let item = TimelineItem(id: "post", post: post, author: StubSocial.person("p"))
        func request(_ id: String, _ kind: String) -> AccountRequest {
            AccountRequest(id: id, account: StubSocial.person("p"), kind: kind, post: item)
        }
        let all = StoredRows<AccountRequest>(.interactionRequests)
        let rows = PagedRows<AccountRequest>()
        await rows.load { _ in ItemsPage([request("1", "reply"), request("2", "quote"), request("3", "reply")]) }
        await rows.save(all, to: feeds, without: ["3"])
        let stored = feeds.values(.interactionRequests, as: AccountRequest.self)
        #expect(stored.map(\.id) == ["1", "2"])
        #expect(stored.allSatisfy { $0.post == nil && $0.postID == "post" })

        let quotes = StoredRows<AccountRequest>(.interactionRequests, part: "quote") { $0.kind == "quote" }
        let shown = PagedRows<AccountRequest>()
        await shown.show(quotes, of: feeds)
        #expect(shown.items.map(\.id) == ["2"])
        #expect(shown.pages == 0, "the stored rows are no page of the server")

        try await model.perform(.request(.interaction("quote"), "2", accept: true))
        #expect(feeds.values(.interactionRequests, as: AccountRequest.self).map(\.id) == ["1"])
    }

    @Test func theReportsShowWithoutTheServer() async {
        let feeds = StubFeeds()
        let report = FiledReport(
            id: "r", account: StubSocial.person("p"), category: "spam", comment: "", state: "open",
            filed: Date(timeIntervalSince1970: 1), statuses: [], room: nil, event: nil)
        let rows = PagedRows<FiledReport>()
        await rows.load { _ in ItemsPage([report]) }
        await rows.save(StoredRows(.reports), to: feeds)

        let later = PagedRows<FiledReport>()
        await later.show(StoredRows(.reports), of: feeds)
        await later.load { _ in throw TimelineLoadError.unreachable }
        #expect(later.items == [report] && later.error != nil)
        // A failed read is no reason to write.
        await PagedRows<FiledReport>().save(StoredRows(.reports), to: feeds)
        #expect(feeds.values(.reports, as: FiledReport.self) == [report])
    }

    // MARK: Pending actions

    @Test func whyARetryFailedOutlivesTheRow() async throws {
        let outbox = RefusingOutbox()
        let service = StubSocial()
        service.outbox = outbox
        let model = service.model
        let observing = Task { await model.observe() }
        let item = outbox.item
        #expect(await eventually { model.pending == [item] })
        await model.retry(item)
        #expect(model.pendingFailures[item.id] != nil)
        await model.discard(item)
        #expect(model.pendingFailures[item.id] != nil)
        outbox.items.yield([])
        #expect(await eventually { model.pendingFailures.isEmpty })
        observing.cancel()
    }
}

/// Holds one unsent action and refuses to change it.
private final class RefusingOutbox: SocialOutbox {
    let item = PendingSocialItem(action: .follow("p", enabled: true))
    let (stream, items) = AsyncStream<[PendingSocialItem]>.makeStream()

    init() { items.yield([item]) }

    func enqueue(_ action: PendingSocialAction) async throws {}
    nonisolated func observe() -> AsyncStream<[PendingSocialItem]> { stream }
    func retry(_ id: UUID) async throws { throw CocoaError(.fileWriteOutOfSpace) }
    func discard(_ id: UUID) async throws { throw CocoaError(.fileWriteOutOfSpace) }
}

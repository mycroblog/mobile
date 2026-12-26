import Domain
import SwiftUI

struct CommunityScreen: View {
    let model: SocialModel
    let page: CommunityRoute

    var body: some View {
        switch page {
        case .overview:
            AlignedList {
                Section("Reading") {
                    link(.lists, "Lists", "list.bullet")
                    link(.tags, "Followed Hashtags", "number")
                    link(.announcements, "Announcements", "megaphone")
                }
                Section("Requests") {
                    link(.follows, "Follow Requests", "person.badge.plus")
                    link(.notifications, "Notification Requests", "bell")
                    link(.interactions, "Interaction Requests", "bubble.left.and.bubble.right")
                }
                Section("Moderation") {
                    link(.blocks, "Blocked Accounts", "nosign")
                    link(.mutes, "Muted Accounts", "speaker.slash")
                    link(.filters, "Keyword Filters", "text.magnifyingglass")
                    link(.reports, "My Reports", "flag")
                    link(.moderation, "Moderation History", "checkmark.shield")
                }
            }
            .navigationTitle("Manage Account")
        case .lists: AccountListsScreen(model: model)
        case .list(let id):
            ListTimeline(model: model, id: id)
        case .members(let id):
            SocialList(model: model, feed: .members(id)) {
                link(.addMember(id), "Add Accounts", "person.badge.plus")
            }.navigationTitle("List Members")
        case .addMember(let id):
            ListMemberPicker(model: model, list: id)
        case .tags:
            StoredList(
                model: model, kind: .tags, empty: "No Followed Hashtags", symbol: "number",
                load: { try await model.client.followedTags() }
            ) { (tag: FollowedTag) in
                NavigationLink(value: SocialRoute.hashtag(tag.name)) { EmojiText("#" + tag.name) }
                    .swipeActions(allowsFullSwipe: false) {
                        CommunityButton(
                            model: model, title: "Unfollow", action: .tag(tag.name, follow: false), destructive: true)
                    }
            }.navigationTitle("Followed Hashtags")
        case .blocks:
            SocialList(model: model, feed: .blocks) { EmptyView() }.navigationTitle("Blocked Accounts")
        case .mutes:
            SocialList(model: model, feed: .mutes) { EmptyView() }.navigationTitle("Muted Accounts")
        case .follows:
            SocialList(model: model, feed: .followRequests) { EmptyView() }.navigationTitle("Follow Requests")
        case .notifications:
            RequestList(model: model, kind: .notifications).navigationTitle("Notification Requests")
        case .notificationRequest(let id):
            NotificationRequestScreen(model: model, id: id)
        case .interactions:
            InteractionRequests(model: model)
        case .filters: KeywordFiltersScreen(model: model)
        case .announcements:
            StoredList(
                model: model, kind: .announcements, updates: .announcements, empty: "No Announcements",
                symbol: "megaphone", load: { try await model.client.announcements() }
            ) { (announcement: ServerAnnouncement) in
                AnnouncementRow(model: model, announcement: announcement)
            }.navigationTitle("Announcements")
                .toolbar { link(.announcementHistory, "Announcement History", "clock.arrow.circlepath") }
        case .announcementHistory:
            CommunityList(
                model: model, updates: .announcements, empty: "No Announcements", symbol: "megaphone",
                stored: StoredRows(.announcementHistory),
                load: { try await model.client.announcementHistory(cursor: $0) }
            ) { item in
                NavigationLink(value: SocialRoute.community(.announcement(item.id))) {
                    VStack(alignment: .leading) {
                        if !item.title.isEmpty { EmojiText(item.title).font(.headline) }
                        Text(item.published, style: .date)
                        if item.ended {
                            Text("Ended").foregroundStyle(.secondary)
                        } else if !item.read, !model.readAnnouncements.contains(item.id) {
                            Label("Unread", systemImage: "circle.fill")
                        }
                    }
                }
            }.navigationTitle("Announcement History")
        case .announcement(let id):
            CommunityList(
                model: model, updates: .announcements, stored: StoredRows(.announcements, id: id),
                load: { _ in ItemsPage([try await model.client.announcement(id)]) }
            ) { item in
                AnnouncementRow(model: model, announcement: item)
            }.navigationTitle("Announcement")
        case .moderation: ModerationScreen(model: model)
        case .reports:
            CommunityList(
                model: model, symbol: "flag", stored: StoredRows(.reports),
                load: { try await model.client.reports(cursor: $0) }
            ) { report in
                ReportRow(report: report)
            }.navigationTitle("My Reports")
        }
    }

    private func link(_ destination: CommunityRoute, _ title: LocalizedStringKey, _ symbol: String) -> some View {
        NavigationLink(value: SocialRoute.community(destination)) { Label(title, systemImage: symbol) }
    }
}

/// A collection the server answers as a whole. It is shown from the store and refreshed beside that.
@Observable
final class StoredItems<Item: Codable & Equatable & Identifiable & Sendable> where Item.ID == String {
    let kind: SocialRecordKind
    private(set) var items: [Item] = []
    private(set) var loaded = false
    private(set) var error: String?
    private var generation = 0

    init(_ kind: SocialRecordKind) { self.kind = kind }

    func follow(using model: SocialModel, fetch: @escaping () async throws -> [Item]) async {
        let first = Task { await refresh(using: model, fetch: fetch) }
        defer { first.cancel() }
        if let feeds = model.feeds {
            do {
                for try await records in feeds.records(kind, id: nil, as: Item.self) {
                    guard !Task.isCancelled else { break }
                    items = records.map(\.value)
                }
            } catch {}
        }
        await first.value
    }

    func refresh(using model: SocialModel, fetch: () async throws -> [Item]) async {
        generation += 1
        let current = generation
        error = nil
        do {
            let new = try await fetch()
            guard current == generation, !Task.isCancelled else { return }
            items = new
            loaded = true
            try? await model.feeds?.save(
                new.map { SocialRecord(id: $0.id, value: $0) }, as: kind, replacing: true)
        } catch {
            if current == generation, !Task.isCancelled { self.error = socialError(error) }
        }
    }
}

struct StoredList<Item: Codable & Equatable & Identifiable & Sendable, Row: View>: View where Item.ID == String {
    let model: SocialModel
    let kind: SocialRecordKind
    let updates: SocialRefresh?
    let empty: LocalizedStringKey
    let symbol: String
    let load: () async throws -> [Item]
    let row: (Item) -> Row
    @State private var items: StoredItems<Item>

    init(
        model: SocialModel, kind: SocialRecordKind, updates: SocialRefresh? = nil, empty: LocalizedStringKey,
        symbol: String, load: @escaping () async throws -> [Item], @ViewBuilder row: @escaping (Item) -> Row
    ) {
        self.model = model
        self.kind = kind
        self.updates = updates
        self.empty = empty
        self.symbol = symbol
        self.load = load
        self.row = row
        _items = State(initialValue: StoredItems(kind))
    }

    var body: some View {
        AlignedList {
            ForEach(items.items) { item in row(item).keepsRow(item.id) }
            if items.items.isEmpty {
                if let error = items.error {
                    FailureView(message: error) { await refresh() }.listState()
                } else if items.loaded {
                    EmptyList(title: empty, symbol: symbol)
                } else {
                    ProgressView().listState()
                }
            }
        }
        .keepsPlace(in: kind.rawValue, rows: items.items.map(\.id), loaded: items.loaded)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if let error = items.error, !items.items.isEmpty { RetryBar(message: error) { await refresh() } }
        }
        .task(id: model.version(of: kind)) { await items.follow(using: model, fetch: load) }
        .task {
            guard let updates, let feeds = model.feeds else { return }
            for await _ in await feeds.refreshes(for: updates) { await refresh() }
        }
        .refreshable { await refresh() }
    }

    private func refresh() async { await items.refresh(using: model, fetch: load) }
}

/// A paged list. It is shown from the store and read from the server beside that. A refresh keeps its length.
struct CommunityList<Item: Codable & Equatable & Identifiable & Sendable, Row: View>: View where Item.ID == String {
    let model: SocialModel
    let updates: SocialRefresh?
    let hidden: Set<Item.ID>
    let empty: LocalizedStringKey
    let symbol: String
    let stored: StoredRows<Item>
    let load: (String?) async throws -> ItemsPage<Item>
    let row: (Item) -> Row
    @State private var rows: PagedRows<Item>
    @Environment(\.keptScreen) private var kept

    init(
        model: SocialModel, updates: SocialRefresh? = nil, hidden: Set<Item.ID> = [],
        empty: LocalizedStringKey = "Nothing to Show", symbol: String = "tray",
        rows: PagedRows<Item> = PagedRows(), stored: StoredRows<Item>,
        load: @escaping (String?) async throws -> ItemsPage<Item>, @ViewBuilder row: @escaping (Item) -> Row
    ) {
        self.model = model
        self.updates = updates
        self.hidden = hidden
        self.empty = empty
        self.symbol = symbol
        self.stored = stored
        self.load = load
        self.row = row
        _rows = State(initialValue: rows)
    }

    var body: some View {
        let shown = rows.items.filter { !hidden.contains($0.id) }
        AlignedList {
            ForEach(shown) { item in row(item).keepsRow(item.id) }
            PageFooter(rows: rows, empty: empty, symbol: symbol, isEmpty: shown.isEmpty, load: fetch)
        }
        .keepsPlace(in: stored.name, rows: shown.map(\.id), loaded: rows.pages > 0, pages: rows.pages)
        .task {
            let changes: AsyncStream<Void>?
            if let updates, let feeds = model.feeds {
                changes = await feeds.refreshes(for: updates)
            } else {
                changes = nil
            }
            await rows.show(stored, of: model.feeds, pages: kept.place(in: stored.name)?.pages)
            await fetch(false)
            if let changes {
                for await _ in changes { await fetch(false) }
            }
        }
        .refreshable { await fetch(false) }
    }

    private func fetch(_ more: Bool) async {
        await rows.load(more: more, keepingLength: true, fetch: load)
        await rows.save(stored, to: model.feeds, without: hidden)
    }
}

private struct InteractionRequests: View {
    let model: SocialModel
    @State private var kind: String?

    var body: some View {
        VStack {
            Picker("Request Type", selection: $kind) {
                Text("All").tag(nil as String?)
                Text("Replies").tag(Optional("reply"))
                Text("Boosts").tag(Optional("announce"))
                Text("Quotes").tag(Optional("quote"))
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            RequestList(model: model, kind: .interaction(kind)).id(kind)
        }
        .navigationTitle("Interaction Requests")
    }
}

private struct RequestList: View {
    let model: SocialModel
    let kind: AccountRequestKind
    @State private var summary: (accounts: Int64, notifications: Int64)?

    var body: some View {
        if let summary {
            Text("\(summary.notifications) notifications from \(summary.accounts) accounts").font(.subheadline)
        }
        // An answered request leaves at once, also when it was answered from the inbox or its own screen.
        CommunityList(
            model: model, updates: kind == .notifications ? .notificationRequests : nil, hidden: model.answered,
            symbol: kind == .notifications ? "bell" : "bubble.left.and.bubble.right", stored: kind.stored, load: load
        ) { request in
            RequestRow(model: model, kind: kind, request: request)
        }
    }

    private func load(_ cursor: String?) async throws -> ItemsPage<AccountRequest> {
        if kind == .notifications, cursor == nil {
            summary = try? await model.client.notificationRequestSummary()
        }
        return try await model.client.requests(kind, cursor: cursor)
    }
}

extension AccountRequestKind {
    var records: SocialRecordKind { self == .notifications ? .notificationRequests : .interactionRequests }

    /// The store has the requests of every type together.
    fileprivate var stored: StoredRows<AccountRequest> {
        guard case .interaction(let type?) = self else { return StoredRows(records) }
        return StoredRows(records, part: type) { $0.kind == type }
    }
}

/// The row opens one place: the waiting notifications, or the post that asks. The answers stay in the row.
private struct RequestRow: View {
    let model: SocialModel
    let kind: AccountRequestKind
    let request: AccountRequest
    @Environment(\.openSocial) private var openSocial

    private var destination: SocialRoute {
        if request.count != nil { return .community(.notificationRequest(request.id)) }
        return (request.postID).map(SocialRoute.thread) ?? .profile(request.account.id)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: destination) { summary }
            HStack {
                CommunityButton(model: model, title: "Accept", action: .request(kind, request.id, accept: true))
                CommunityButton(
                    model: model, title: kind == .notifications ? "Dismiss" : "Reject",
                    action: .request(kind, request.id, accept: false), destructive: true)
                Spacer()
                if let id = request.original, let openSocial {
                    Button("Open My Post") { openSocial.open(.thread(id)) }.buttonStyle(.borderless)
                }
            }
        }
        .padding(.vertical, 6)
        .menuRowSeparator()
        .contextMenu {
            if let openSocial {
                Button("View Profile", systemImage: "person.crop.circle") {
                    openSocial.open(.profile(request.account.id))
                }
            }
        }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 8) {
            AccountLabel(account: request.account)
            if let count = request.count {
                Text("\(count) waiting notifications").font(.subheadline).foregroundStyle(.secondary)
            } else {
                switch request.kind {
                case "announce": Text("Boost")
                case "reply": Text("Reply")
                case "quote": Text("Quote")
                default: Text("Interaction")
                }
            }
            if let item = request.post {
                if let warning = item.post.displayedWarning {
                    RunsText(runs: warning, textStyle: .subheadline)
                } else if let article = item.post.article {
                    EmojiText(article.title)
                } else {
                    PostContentView(blocks: item.post.content)
                }
            }
        }
    }
}

private struct ReportRow: View {
    let report: FiledReport

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Group {
                switch report.state {
                case "open": Text("Awaiting Review")
                case "resolved": Text("Resolved")
                default: Text("Unknown Status")
                }
            }.font(.headline)
            Text(report.filed, style: .date).foregroundStyle(.secondary)
            if let account = report.account { AccountLabel(account: account) }
            switch ReportReason(rawValue: report.category) {
            case .spam: Text("Spam")
            case .legal: Text("Illegal Content")
            case .violation: Text("Server Rule Violation")
            case .other, nil: Text("Other")
            }
            if !report.comment.isEmpty { EmojiText(report.comment) }
            if let event = report.event { NavigationLink("Event", value: SocialRoute.event(event)) }
            if let room = report.room { NavigationLink("Voice Room", value: SocialRoute.voice(room)) }
            ForEach(Array(report.statuses.enumerated()), id: \.element) { index, id in
                NavigationLink(value: SocialRoute.thread(id)) { Text("Reported Post \(index + 1)") }
            }
        }
        .padding(.vertical, 6)
    }
}

private struct AnnouncementRow: View {
    let model: SocialModel
    let announcement: ServerAnnouncement

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !announcement.title.isEmpty { EmojiText(announcement.title).font(.headline) }
            Text(announcement.published, style: .date).font(.subheadline).foregroundStyle(.secondary)
            PostContentView(blocks: announcement.content)
            if let revised = announcement.revised, revised > announcement.published {
                Text("Updated \(revised.formatted())").font(.caption)
            }
            if announcement.ended {
                Text("Ended").foregroundStyle(.secondary)
            } else if let end = announcement.endsAt {
                Text("Ends \(end.formatted())").font(.caption)
            }
            let read = announcement.read || model.readAnnouncements.contains(announcement.id)
            if !read && !announcement.ended {
                CommunityButton(model: model, title: "Mark Read", action: .markAnnouncementRead(announcement.id))
            } else if read {
                Label("Read", systemImage: "checkmark").font(.caption)
            }
        }
        .padding(.vertical, 6)
    }
}

struct CommunityButton: View {
    let model: SocialModel
    let title: LocalizedStringKey
    let action: CommunityAction
    var destructive = false
    var done: () -> Void = {}
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        Button(title, role: destructive ? .destructive : nil) {
            saving = true
            Task {
                defer { saving = false }
                do {
                    try await model.perform(action)
                    done()
                } catch { self.error = socialError(error) }
            }
        }
        .buttonStyle(.bordered)
        .disabled(saving)
        .alert(
            "Could Not Complete Action", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(verbatim: error ?? "")
        }
    }
}

struct SocialAccountRow: View {
    let model: SocialModel
    let feed: SocialFeed
    let account: Account
    var mute: MuteDetails?
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        ProfileLink(account: account) {
            PersonRow(account: account, accessoryBelow: feed == .followRequests) {
                if let mute {
                    if mute.hideNotifications { Label("Notifications silenced", systemImage: "bell.slash") }
                    if let end = mute.expiresAt { Text("Until \(end.formatted())") }
                }
                if let error { Text(verbatim: error).foregroundStyle(.red) }
            } accessory: {
                action
            }
        }
    }

    @ViewBuilder private var action: some View {
        switch feed {
        case .accounts: QuickFollow(model: model, account: account).buttonStyle(.bordered)
        case .blocks: Button("Unblock") { act(.unblock) }.buttonStyle(.bordered).disabled(saving)
        case .mutes: Button("Unmute") { act(.unmute) }.buttonStyle(.bordered).disabled(saving)
        case .followRequests:
            HStack {
                CommunityButton(model: model, title: "Accept", action: .followRequest(account.id, accept: true))
                CommunityButton(
                    model: model, title: "Reject", action: .followRequest(account.id, accept: false),
                    destructive: true)
            }
        case .members(let id):
            CommunityButton(
                model: model, title: "Remove", action: .member(list: id, account: account.id, add: false),
                destructive: true
            )
            .accessibilityLabel("Remove from List")
        default: EmptyView()
        }
    }

    private func act(_ action: RelationshipAction) {
        saving = true
        Task {
            defer { saving = false }
            do {
                try await model.change(action, of: account.id)
            } catch { self.error = socialError(error) }
        }
    }
}

struct FollowTagButton: View {
    let model: SocialModel
    let name: String
    @State private var tag: TagInfo?
    @State private var error: String?

    var body: some View {
        Group {
            if let tag {
                let following = tag.following
                if let url = tag.url { ShareLink(item: url) }
                CommunityButton(
                    model: model, title: following ? "Unfollow Hashtag" : "Follow Hashtag",
                    action: .tag(name, follow: !following)
                ) {
                    self.tag = TagInfo(name: tag.name, url: tag.url, following: !following)
                }
            } else if let error {
                SocialFailure(message: error) { Task { await load() } }
            } else {
                ProgressView()
            }
        }
        .task { await load() }
    }

    private func load() async {
        error = nil
        do {
            tag = try await model.client.tagInfo(name)
        } catch { if !Task.isCancelled { self.error = socialError(error) } }
    }
}

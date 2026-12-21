import Domain
import SwiftUI

extension EnvironmentValues {
    @Entry var addingListID: String?
}

struct CommunityScreen: View {
    let model: SocialModel
    let page: CommunityRoute

    var body: some View {
        switch page {
        case .overview:
            List {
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
            SocialList(model: model, feed: .list(id)) {
                link(.members(id), "Members", "person.2")
            }.navigationTitle("List Timeline")
        case .members(let id):
            SocialList(model: model, feed: .members(id)) {
                link(.addMember(id), "Add from Following", "person.badge.plus")
            }.navigationTitle("List Members")
        case .addMember(let id):
            SocialList(model: model, feed: .following(model.account.accountID)) { EmptyView() }
                .environment(\.addingListID, id)
                .navigationTitle("Add to List")
        case .tags:
            CommunityList(model: model, load: { _ in ItemsPage(try await model.client.followedTags()) }) { tag in
                NavigationLink(value: SocialRoute.hashtag(tag.name)) { Text(verbatim: "#" + tag.name) }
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
            CommunityList(model: model, load: { _ in ItemsPage(try await model.client.announcements()) }) {
                announcement in
                AnnouncementRow(model: model, announcement: announcement)
            }.navigationTitle("Announcements")
        case .moderation: ModerationScreen(model: model)
        case .reports:
            CommunityList(model: model, load: { try await model.client.reports(cursor: $0) }) { report in
                ReportRow(report: report)
            }.navigationTitle("My Reports")
        }
    }

    private func link(_ destination: CommunityRoute, _ title: LocalizedStringKey, _ symbol: String) -> some View {
        NavigationLink(value: SocialRoute.community(destination)) { Label(title, systemImage: symbol) }
    }
}

struct CommunityList<Item: Identifiable & Sendable, Row: View>: View {
    let model: SocialModel
    let load: (String?) async throws -> ItemsPage<Item>
    @ViewBuilder let row: (Item) -> Row
    @State private var rows = PagedRows<Item>()

    var body: some View {
        List {
            ForEach(rows.items) { item in row(item) }
            PageFooter(rows: rows, empty: "Nothing to show.", load: fetch)
        }
        .task(id: model.revision) { await fetch(false) }
        .refreshable { await fetch(false) }
    }

    private func fetch(_ more: Bool) async { await rows.load(more: more, fetch: load) }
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
        CommunityList(model: model, load: load) { request in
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

private struct RequestRow: View {
    let model: SocialModel
    let kind: AccountRequestKind
    let request: AccountRequest
    @State private var revealed = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: SocialRoute.profile(request.account.id)) { AccountLabel(account: request.account) }
            if let count = request.count {
                NavigationLink(value: SocialRoute.community(.notificationRequest(request.id))) {
                    Text("View notifications (\(count))").font(.subheadline)
                }
            } else {
                Text(verbatim: request.kind == "announce" ? String(localized: "Boost") : request.kind.capitalized)
            }
            if let item = request.post {
                if let warning = item.post.displayedWarning, !revealed {
                    RunsText(runs: warning, textStyle: .subheadline)
                    Button("Show Content") { revealed = true }.buttonStyle(.bordered)
                } else if let article = item.post.article {
                    Text(verbatim: article.title)
                } else {
                    PostContentView(blocks: item.post.content)
                }
            }
            if let id = request.original {
                NavigationLink("Open My Post", value: SocialRoute.thread(id))
            }
            HStack {
                CommunityButton(model: model, title: "Accept", action: .request(kind, request.id, accept: true))
                CommunityButton(
                    model: model, title: kind == .notifications ? "Dismiss" : "Reject",
                    action: .request(kind, request.id, accept: false), destructive: true)
            }
        }
        .padding(.vertical, 6)
    }
}

private struct ReportRow: View {
    let report: FiledReport

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(verbatim: report.state.capitalized).font(.headline)
            Text(report.filed, style: .date).foregroundStyle(.secondary)
            if let account = report.account { AccountLabel(account: account) }
            Text(verbatim: report.category.capitalized)
            if !report.comment.isEmpty { Text(verbatim: report.comment) }
            if let event = report.event { NavigationLink("Event", value: SocialRoute.event(event)) }
            if let room = report.room { NavigationLink("Voice Room", value: SocialRoute.voice(room)) }
            ForEach(report.statuses, id: \.self) { id in
                NavigationLink("Reported Post", value: SocialRoute.thread(id))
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
            if !announcement.title.isEmpty { Text(verbatim: announcement.title).font(.headline) }
            Text(announcement.published, style: .date).font(.subheadline).foregroundStyle(.secondary)
            PostContentView(blocks: announcement.content)
            if !announcement.read {
                CommunityButton(model: model, title: "Mark Read", action: .markAnnouncementRead(announcement.id))
            } else {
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
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        Button(title, role: destructive ? .destructive : nil) {
            saving = true
            Task {
                defer { saving = false }
                do { try await model.perform(action) } catch { self.error = socialError(error) }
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
    @Environment(\.addingListID) private var listID
    @Environment(\.dismiss) private var dismiss
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: SocialRoute.profile(account.id)) { AccountLabel(account: account) }
            HStack {
                switch feed {
                case .blocks: Button("Unblock") { act(.unblock) }
                case .mutes: Button("Unmute") { act(.unmute) }
                case .followRequests:
                    CommunityButton(model: model, title: "Accept", action: .followRequest(account.id, accept: true))
                    CommunityButton(
                        model: model, title: "Reject", action: .followRequest(account.id, accept: false),
                        destructive: true)
                case .members(let id):
                    CommunityButton(
                        model: model, title: "Remove from List",
                        action: .member(list: id, account: account.id, add: false), destructive: true)
                case .following:
                    if listID != nil { Button("Add to List") { act(nil) } }
                default: EmptyView()
                }
            }
            .buttonStyle(.bordered)
            .disabled(saving)
            if let error { Text(verbatim: error).foregroundStyle(.red) }
        }
    }

    private func act(_ action: RelationshipAction?) {
        saving = true
        Task {
            defer { saving = false }
            do {
                if let action {
                    _ = try await model.client.changeRelationship(account.id, action: action)
                    await model.changed(.relationship)
                } else if let listID {
                    try await model.perform(.member(list: listID, account: account.id, add: true))
                    dismiss()
                }
            } catch { self.error = socialError(error) }
        }
    }
}

struct FollowTagButton: View {
    let model: SocialModel
    let name: String
    @State private var following: Bool?
    @State private var error: String?

    var body: some View {
        Group {
            if let following {
                CommunityButton(
                    model: model, title: following ? "Unfollow Hashtag" : "Follow Hashtag",
                    action: .tag(name, follow: !following))
            } else if let error {
                SocialFailure(message: error) { Task { await load() } }
            } else {
                ProgressView()
            }
        }
        .task(id: model.revision) { await load() }
    }

    private func load() async {
        error = nil
        do {
            let tags = try await model.client.followedTags()
            following = tags.contains { $0.name.caseInsensitiveCompare(name) == .orderedSame }
        } catch { if !Task.isCancelled { self.error = socialError(error) } }
    }
}

import Domain
import SwiftUI

struct OpenNotificationRequests {
    let open: (CommunityRoute) -> Void
}

extension EnvironmentValues {
    @Entry var openNotificationRequests: OpenNotificationRequests?
}

struct NotificationsScreen: View {
    @Environment(\.openNotificationRequests) private var requests
    @Environment(\.socialModel) private var socialModel
    @State private var reporting: NotificationItem?
    @State private var markingThrough: String?
    @State private var failure: String?
    @State private var updating = false
    @State private var mentions = false
    @State private var expanded: Set<String> = []
    @State private var follows = Set<String>()
    @State private var interactions = Set<String>()
    @State private var moreFollows = false
    @State private var moreInteractions = false
    @State private var revision = 0
    let model: NotificationsModel
    let selection: String?
    let requestPush: (() -> Void)?
    let open: (String) -> Void

    var body: some View {
        let groups = NotificationGroup.rows(model.snapshot.items, mentions: mentions)
        List {
            Picker("Notification Filter", selection: $mentions) {
                Text("All").tag(false)
                Text("Mentions").tag(true)
            }
            .pickerStyle(.segmented)
            .feedRowSeparator()
            .id(TabListAnchor.start)
            if !mentions, let requests {
                if !follows.isEmpty {
                    Button("Follow Requests (\(follows.count)\(moreFollows ? "+" : ""))") { requests.open(.follows) }
                        .feedRowSeparator()
                }
                if !interactions.isEmpty {
                    Button("Interaction Requests (\(interactions.count)\(moreInteractions ? "+" : ""))") {
                        requests.open(.interactions)
                    }.feedRowSeparator()
                }
            }
            if case .failed(let error, let retryAt) = model.status {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Could Not Load Notifications")
                        .font(.headline)
                    if case .problem(let title, _) = error { Text(verbatim: title) }
                    RetryButton(retryAt: retryAt) { Task { await model.retry() } }
                        .buttonStyle(.bordered)
                }.feedRowSeparator()
            }
            if groups.isEmpty, model.status == .idle, model.snapshot.wasLoaded {
                ContentUnavailableView(mentions ? "No Mentions" : "No Notifications", systemImage: "bell")
                    .feedRowSeparator()
            } else if groups.isEmpty, model.status == .refreshing {
                ProgressView("Loading notifications…")
                    .feedRowSeparator()
            }
            ForEach(groups) { group in
                if expanded.contains(group.id) {
                    entry(group.first, members: [group.first], groupSize: group.items.count)
                    ForEach(group.others) { item in entry(item, members: [item]) }
                } else {
                    entry(group.summary, members: group.items, groupSize: group.items.count)
                }
            }
            if model.status == .loadingOlder {
                ProgressView("Loading older notifications…")
                    .feedRowSeparator()
            } else if model.snapshot.hasOlder, model.status == .idle {
                Button("Load Older Notifications") { Task { await model.loadOlder() } }
                    .feedRowSeparator()
            }
        }
        .scrollOnTabReselection(to: TabListAnchor.start)
        .listStyle(.plain)
        .navigationTitle(TopLevelDestination.notifications.title)
        .sheet(item: $reporting) { item in
            if let socialModel, socialModel.account.context == model.context, let account = item.account {
                let evidence = item.status?.post
                ReportScreen(
                    model: socialModel, target: .person(account),
                    post: evidence?.accountID == account.id ? evidence : nil)
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if let requestPush {
                    Button("Turn On Notifications", systemImage: "bell.badge", action: requestPush)
                }
                if let requests {
                    Button("Notification Requests", systemImage: "tray") { requests.open(.notifications) }
                }
            }
            ToolbarItem(placement: .secondaryAction) {
                if let newest = model.snapshot.items.first, model.snapshot.unreadCount > 0 {
                    Button("Mark All as Read", systemImage: "checkmark.circle") { markingThrough = newest.id }
                        .disabled(updating)
                }
            }
        }
        .confirmationDialog(
            "Mark all as read across devices?",
            isPresented: Binding(get: { markingThrough != nil }, set: { if !$0 { markingThrough = nil } }),
            titleVisibility: .visible, presenting: markingThrough
        ) { id in
            Button("Mark All as Read") { perform { try await model.markThrough(id) } }
        } message: { _ in
            Text("This includes older notifications and notifications not shown in this app.")
        }
        .alert(
            "Could Not Update Notifications",
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(failure ?? "")
        }
        .refreshable {
            await model.refresh()
            await loadRequests()
        }
        .task { await model.refresh() }
        .task(id: socialModel?.revision) { await loadRequests() }
        .onChange(of: model.snapshot.items.first?.id) {
            if model.snapshot.items.first?.requestAction != nil { Task { await loadRequests() } }
        }
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        guard !updating else { return }
        updating = true
        Task {
            defer { updating = false }
            do { try await action() } catch { failure = socialError(error) }
        }
    }

    private func loadRequests() async {
        guard let socialModel, socialModel.account.context == model.context else { return }
        revision += 1
        let started = revision
        if let page = try? await socialModel.client.page(.followRequests, cursor: nil), !Task.isCancelled,
            started == revision
        {
            follows = Set(page.entries.map(\.id))
            moreFollows = page.nextCursor != nil
        }
        guard !Task.isCancelled, started == revision else { return }
        if let page = try? await socialModel.client.requests(.interaction(nil), cursor: nil), !Task.isCancelled,
            started == revision
        {
            interactions = Set(page.items.map(\.id))
            moreInteractions = page.cursor != nil
        }
    }

    private func entry(_ item: NotificationItem, members: [NotificationItem], groupSize: Int = 1) -> some View {
        VStack(alignment: .leading) {
            row(item, members: members)
            if groupSize > 1 {
                Button {
                    if expanded.contains(item.id) { expanded.remove(item.id) } else { expanded.insert(item.id) }
                } label: {
                    if expanded.contains(item.id) {
                        Label("Collapse Group", systemImage: "chevron.up")
                    } else {
                        Label("Show All (\(groupSize))", systemImage: "chevron.down")
                    }
                }
                .buttonStyle(.borderless)
                .font(.footnote)
            }
            if let socialModel, socialModel.account.context == model.context, item.status?.post.filterLabel == nil {
                NotificationActions(
                    item: item, social: socialModel,
                    pending: item.kind == "follow_request"
                        ? follows.contains(item.account?.id ?? "")
                        : interactions.contains(item.details.interactionID ?? ""))
            }
        }
        .feedRowSeparator(selected: members.contains { $0.id == selection })
        .swipeActions(allowsFullSwipe: false) {
            if members.count == 1 {
                Button("Dismiss", systemImage: "xmark", role: .destructive) {
                    perform { try await model.dismiss(item.id) }
                }
                .disabled(updating)
                if let actor = item.account, item.status?.post.filterLabel == nil,
                    actor.id != model.context.accountID, socialModel?.account.context == model.context
                {
                    Button("Report", systemImage: "flag") { reporting = item }
                }
            }
        }
    }

    private func row(_ item: NotificationItem, members: [NotificationItem]) -> some View {
        Button {
            open(item.id)
            Task {
                for member in members { await model.markRead(member) }
            }
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                NotificationSummary(item: item, additional: members.count - 1)
                if members.contains(where: { model.failedReads.contains($0.id) && !$0.isRead }) {
                    Text("Could not mark as read. Tap to try again.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("notification-\(item.id)")
        .accessibilityAddTraits(members.contains(where: { $0.id == selection }) ? .isSelected : [])
        .accessibilityValue(item.isRead ? Text("Read") : Text("Unread"))
    }
}

struct NotificationSummary: View {
    let item: NotificationItem
    var additional = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Image(systemName: symbol)
                    .foregroundStyle(.tint)
                    .accessibilityHidden(true)
                Text(item.createdAt, style: .relative)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if !item.isRead {
                    Spacer()
                    Image(systemName: "circle.fill")
                        .font(.caption2)
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            if let label = item.status?.post.filterLabel {
                Text("Matches filter: \(label)")
            } else {
                titleAndExcerpt
            }
        }
    }

    private var titleAndExcerpt: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title(actor: HandleText.breakable(actor)))
                .fontWeight(item.isRead ? .regular : .semibold)
                .accessibilityLabel(Text(title(actor: actor)))
            if let reaction = item.reaction {
                ReactionGlyph(reaction: reaction)
            } else if let subject = item.details.subject, !subject.isEmpty {
                Text(verbatim: subject).lineLimit(2)
            }
            if let excerpt = item.excerpt {
                Text(verbatim: excerpt)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
    }

    private var actor: String {
        item.account?.handle ?? item.account?.displayName.plainText ?? String(localized: "Someone")
    }

    private var symbol: String {
        switch item.kind {
        case "mention": "at"
        case "favourite": "star.fill"
        case "boost": "arrow.2.squarepath"
        case "follow", "follow_request", "follow_accepted": "person.badge.plus"
        default: "bell"
        }
    }

    private func title(actor: String) -> LocalizedStringKey {
        switch item.kind {
        case "mention": "\(actor) mentioned you"
        case "favourite" where additional > 0: "\(actor) and \(additional) more favourited your post"
        case "boost" where additional > 0: "\(actor) and \(additional) more boosted your post"
        case "favourite": "\(actor) favourited your post"
        case "boost": "\(actor) boosted your post"
        case "follow": "\(actor) followed you"
        case "follow_request": "\(actor) requested to follow you"
        case "follow_accepted": "\(actor) accepted your follow request"
        case "reply_request": "\(actor) wants to reply"
        case "quote_request": "\(actor) wants to quote your post"
        case "boost_request": "\(actor) wants to boost your post"
        case "interaction_accepted": "\(actor) approved your interaction"
        case "interaction_rejected": "\(actor) declined your interaction"
        case "poll_closed": "Voting has ended"
        case "scheduled_status_failed": "Scheduled post could not be published"
        case "event_invited": "\(actor) invited you to an event"
        case "event_board_posted": "\(actor) posted on an event board"
        case "voice_room_invited": "\(actor) invited you to a voice chat"
        case "voice_room_started": "\(actor) started a voice chat"
        case "account_moved": "\(actor) moved accounts"
        case "reaction": "\(actor) reacted to your post"
        case "quote": "\(actor) quoted your post"
        case "status": "\(actor) posted"
        default:
            if item.account != nil {
                "\(actor) · \(item.kind.replacingOccurrences(of: "_", with: " "))"
            } else {
                "\(item.kind.replacingOccurrences(of: "_", with: " ").capitalized)"
            }
        }
    }
}

/// A notification without a status opens its actor, with the full profile available on the web.
struct NotificationAccount: View {
    let account: Account
    @Environment(\.openAuthor) private var openAuthor
    @Environment(\.socialModel) private var socialModel
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 72

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                Avatar(url: account.avatar)
                    .frame(width: avatarSize, height: avatarSize)
                RunsText(runs: account.displayName, textStyle: .title2)
                    .accessibilityAddTraits(.isHeader)
                if let handle = account.handle {
                    HandleText(address: handle)
                        .foregroundStyle(.secondary)
                }
                if let openAuthor, socialModel != nil {
                    Button("View Profile") { openAuthor.open(account.id) }.buttonStyle(.bordered)
                } else if let url = account.url, let scheme = url.scheme?.lowercased(),
                    scheme == "https" || scheme == "http"
                {
                    Link("View Profile", destination: url)
                        .buttonStyle(.bordered)
                }
            }
            .padding()
            .frame(maxWidth: .infinity)
        }
        .navigationTitle("Account")
        .navigationBarTitleDisplayMode(.inline)
    }
}

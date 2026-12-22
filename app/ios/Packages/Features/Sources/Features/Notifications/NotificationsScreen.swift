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
            if case .failed(let error, let retryAt) = model.status, !model.failedToLoadOlder {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Could Not Load Notifications")
                        .font(.headline)
                    if case .problem(let title, _) = error { Text(verbatim: title) }
                    RetryButton(retryAt: retryAt) { Task { await model.retry() } }
                        .buttonStyle(.bordered)
                }.feedRowSeparator()
            }
            if groups.isEmpty, model.status == .idle, model.snapshot.wasLoaded, !model.snapshot.hasOlder {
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
            if model.snapshot.hasOlder || model.failedToLoadOlder {
                OlderPages(
                    hasOlder: model.snapshot.hasOlder, loading: !model.canLoadOlder,
                    failure: model.failedToLoadOlder ? String(localized: "Could Not Load Notifications") : nil,
                    page: model.snapshot.items.last?.id
                ) {
                    await model.loadOlder()
                }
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
        .task(id: socialModel?.answers) { await loadRequests() }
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
                    pending: item.type == .followRequest
                        ? follows.contains(item.account?.id ?? "")
                        : interactions.contains(item.details.interactionID ?? ""))
            }
        }
        .feedRowSeparator(selected: members.contains { $0.id == selection })
        .swipeActions(allowsFullSwipe: false) {
            Button(
                members.count > 1 ? LocalizedStringKey("Dismiss All") : "Dismiss", systemImage: "xmark",
                role: .destructive
            ) {
                perform { try await model.dismiss(members.map(\.id)) }
            }
            .disabled(updating)
            if members.count == 1 {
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
            Task { await model.markRead(members) }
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
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 40

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            picture
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    if let label = item.status?.post.filterLabel {
                        Text("Matches filter: \(label)")
                    } else {
                        Text(item.title(additional: additional)).fontWeight(item.isRead ? .regular : .semibold)
                    }
                    Spacer(minLength: 0)
                    Text(item.createdAt, format: .relative(presentation: .numeric, unitsStyle: .abbreviated))
                        .font(.caption).foregroundStyle(.secondary).fixedSize()
                    if !item.isRead {
                        Image(systemName: "circle.fill").font(.caption2).foregroundStyle(.tint)
                            .accessibilityHidden(true)
                    }
                }
                if item.status?.post.filterLabel == nil { content }
            }
        }
    }

    /// The actor with what happened on the corner, or only what happened for a notice of the server.
    @ViewBuilder private var picture: some View {
        if let account = item.account, item.status?.post.filterLabel == nil {
            Avatar(url: account.avatar)
                .frame(width: avatarSize, height: avatarSize)
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: item.symbol)
                        .font(.caption2.bold())
                        .foregroundStyle(.white)
                        .padding(4)
                        .background(.tint, in: Circle())
                        .overlay(Circle().stroke(.background, lineWidth: 2))
                        .offset(x: 6, y: 6)
                        .accessibilityHidden(true)
                }
        } else {
            Image(systemName: item.symbol)
                .font(.title3)
                .foregroundStyle(.tint)
                .frame(width: avatarSize, height: avatarSize)
                .accessibilityHidden(true)
        }
    }

    @ViewBuilder private var content: some View {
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

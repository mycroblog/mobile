import Domain
import SwiftUI

struct OpenNotificationRequests {
    let open: () -> Void
}

extension EnvironmentValues {
    @Entry var openNotificationRequests: OpenNotificationRequests?
}

struct NotificationsScreen: View {
    @Environment(\.openNotificationRequests) private var requests
    @State private var markingThrough: String?
    @State private var failure: String?
    @State private var updating = false
    let model: NotificationsModel
    let selection: String?
    let requestPush: (() -> Void)?
    let open: (String) -> Void

    var body: some View {
        List {
            if case .failed(let error, let retryAt) = model.status {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Could Not Load Notifications")
                        .font(.headline)
                    if case .problem(let title, _) = error { Text(verbatim: title) }
                    RetryButton(retryAt: retryAt) { Task { await model.retry() } }
                        .buttonStyle(.bordered)
                }
            }
            ForEach(model.snapshot.items) { item in
                row(item)
                    .swipeActions(allowsFullSwipe: false) {
                        Button("Dismiss", systemImage: "xmark", role: .destructive) {
                            perform { try await model.dismiss(item.id) }
                        }
                        .disabled(updating)
                    }
            }
            if model.status == .loadingOlder {
                ProgressView("Loading older notifications…")
            } else if model.snapshot.hasOlder, model.status == .idle {
                Button("Load Older Notifications") { Task { await model.loadOlder() } }
            }
        }
        .listStyle(.plain)
        .overlay {
            if model.snapshot.items.isEmpty {
                switch model.status {
                case .failed:
                    EmptyView()
                case .idle where model.snapshot.wasLoaded:
                    ContentUnavailableView("No Notifications", systemImage: "bell")
                default:
                    ProgressView("Loading notifications…")
                }
            }
        }
        .navigationTitle(TopLevelDestination.notifications.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if let requestPush {
                    Button("Turn On Notifications", systemImage: "bell.badge", action: requestPush)
                }
                if let requests {
                    Button("Notification Requests", systemImage: "tray", action: requests.open)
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
        .refreshable { await model.refresh() }
        .task { await model.refresh() }
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        guard !updating else { return }
        updating = true
        Task {
            defer { updating = false }
            do { try await action() } catch { failure = socialError(error) }
        }
    }

    private func row(_ item: NotificationItem) -> some View {
        Button {
            open(item.id)
            Task { await model.markRead(item) }
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                NotificationSummary(item: item)
                if model.failedReads.contains(item.id), !item.isRead {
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
        .listRowBackground(selection == item.id ? Color.accentColor.opacity(0.12) : nil)
        .accessibilityIdentifier("notification-\(item.id)")
        .accessibilityAddTraits(selection == item.id ? .isSelected : [])
        .accessibilityValue(item.isRead ? Text("Read") : Text("Unread"))
    }
}

struct NotificationSummary: View {
    let item: NotificationItem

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
            Text(title(actor: HandleText.breakable(actor)))
                .fontWeight(item.isRead ? .regular : .semibold)
                .accessibilityLabel(Text(title(actor: actor)))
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
        case "favourite": "\(actor) favourited your post"
        case "boost": "\(actor) boosted your post"
        case "follow": "\(actor) followed you"
        case "follow_request": "\(actor) requested to follow you"
        case "follow_accepted": "\(actor) accepted your follow request"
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

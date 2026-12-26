import Domain
import SwiftUI

/// Waiting notifications do not enter the inbox or affect the marker before acceptance.
struct NotificationRequestScreen: View {
    let model: SocialModel
    let id: String
    @Environment(\.dismiss) private var dismiss
    @State private var request: AccountRequest?
    @State private var rows = PagedRows<NotificationItem>()
    @State private var updating = false
    @State private var failure: String?

    var body: some View {
        AlignedList {
            if let request {
                ProfileLink(account: request.account) { PersonRow(account: request.account) }
                HStack {
                    Button("Accept") { respond(true) }
                    Button("Dismiss", role: .destructive) { respond(false) }
                }
                .buttonStyle(.bordered)
                .disabled(updating)
            }
            if let failure { Text(verbatim: failure).foregroundStyle(.red) }
            ForEach(rows.items) { item in
                if let post = item.status?.post {
                    NavigationLink(value: SocialRoute.thread(post.id)) { NotificationSummary(item: item) }
                } else if let event = item.eventID {
                    NavigationLink(value: SocialRoute.event(event)) { NotificationSummary(item: item) }
                } else if let room = item.voiceRoomID {
                    NavigationLink(value: SocialRoute.voice(room)) { NotificationSummary(item: item) }
                } else {
                    NotificationSummary(item: item)
                }
            }
            PageFooter(rows: rows, empty: "No Notifications", symbol: "bell", place: .below, load: load)
        }
        .navigationTitle("Notification Request")
        .task(id: id) {
            let changes = await model.feeds?.refreshes(for: .notificationRequests)
            await showStored()
            await load(false)
            if let changes {
                for await _ in changes where !updating { await load(false) }
            }
        }
        .refreshable { await load(false) }
    }

    /// Who asks is known from the list. The notifications that wait are read each time.
    private func showStored() async {
        guard request == nil, let feeds = model.feeds else { return }
        do {
            for try await records in feeds.records(.notificationRequests, id: id, as: AccountRequest.self) {
                request = records.first?.value
                return
            }
        } catch {}
    }

    private func load(_ more: Bool) async {
        await rows.load(more: more, keepingLength: true) { cursor in
            if cursor == nil {
                do {
                    request = try await model.client.notificationRequest(id)
                } catch TimelineLoadError.notFound {
                    // The request may have been handled on another device.
                    request = nil
                    return ItemsPage([])
                }
            }
            return try await model.client.requestedNotifications(id, cursor: cursor)
        }
    }

    private func respond(_ accept: Bool) {
        guard !updating else { return }
        updating = true
        Task {
            defer { updating = false }
            do {
                try await model.perform(.request(.notifications, id, accept: accept))
                dismiss()
            } catch {
                failure = socialError(error)
            }
        }
    }
}

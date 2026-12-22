import Domain
import SwiftUI

/// Request notifications survive an answer. Offer inline answers only for confirmed pending requests.
struct NotificationActions: View {
    let item: NotificationItem
    let social: SocialModel
    let pending: Bool
    @Environment(\.posting) private var posting
    @Environment(\.openNotificationRequests) private var requests
    @State private var working = false
    @State private var result: String?
    @State private var problem: String?
    @State private var confirming = false

    var body: some View {
        VStack(alignment: .leading) {
            if let result {
                Text(verbatim: result).foregroundStyle(.secondary)
            } else if item.type == .follow, let id = item.account?.id, id != social.account.accountID {
                Button("Follow Back", systemImage: "person.badge.plus") {
                    perform {
                        let relationship = try await social.client.relationship(id)
                        await social.keep([id: relationship])
                        if relationship.following {
                            result = String(localized: "Following")
                        } else if relationship.requested {
                            result = String(localized: "Requested")
                        } else if !relationship.blocking {
                            try await social.follow(id, enabled: true)
                            result = String(localized: "Follow submitted")
                        } else {
                            problem = String(localized: "This account is blocked.")
                        }
                    }
                }
                .disabled(social.pending(.follow(id, enabled: true)) != nil)
            } else if let action = item.requestAction, pending {
                HStack {
                    Button("Approve") {
                        perform {
                            try await social.perform(action(true))
                            result = String(localized: "Approved")
                        }
                    }
                    Button("Decline", role: .destructive) { confirming = true }
                        .confirmationDialog(
                            "Decline this request?", isPresented: $confirming, titleVisibility: .visible
                        ) {
                            Button("Decline", role: .destructive) {
                                perform {
                                    try await social.perform(action(false))
                                    result = String(localized: "Declined")
                                }
                            }
                        }
                }
            } else if let id = item.details.draftID, let posting, posting.account.context == social.account.context {
                Button("Edit Draft", systemImage: "square.and.pencil") {
                    perform { posting.present(try await social.client.serverDraft(id).draft) }
                }
            } else if let route = item.community, let requests {
                Button {
                    requests.open(route)
                } label: {
                    switch route {
                    case .moderation: Text("Moderation History")
                    case .reports: Text("My Reports")
                    case .announcements: Text("Announcements")
                    case .announcement: Text("View Announcement")
                    case .follows: Text("Follow Requests")
                    default: Text("Interaction Requests")
                    }
                }
            }
            if item.type == .follow, let id = item.account?.id,
                let operation = social.pending(.follow(id, enabled: true))
            {
                PendingActionRow(model: social, item: operation)
            }
            if working { ProgressView() }
            if let problem { Text(verbatim: problem).foregroundStyle(.red) }
        }
        .buttonStyle(.bordered)
        .disabled(working)
    }

    private func perform(_ operation: @escaping () async throws -> Void) {
        guard !working else { return }
        working = true
        problem = nil
        Task {
            defer { working = false }
            do { try await operation() } catch { problem = socialError(error) }
        }
    }
}

struct NotificationNotice: View {
    let item: NotificationItem
    let social: SocialModel
    let openPost: (String) -> Void
    @Environment(\.openAuthor) private var author
    @State private var saving = false
    @State private var failure: String?

    var body: some View {
        let details = item.details
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                NotificationSummary(item: item)
                if item.status?.post.filterLabel == nil {
                    if let content = details.announcement { PostContentView(blocks: content) }
                    if let id = details.announcementID, details.announcementRead != true,
                        !social.readAnnouncements.contains(id)
                    {
                        Button("Mark Announcement Read") {
                            saving = true
                            failure = nil
                            Task {
                                defer { saving = false }
                                do {
                                    try await social.perform(.markAnnouncementRead(id))
                                } catch { failure = socialError(error) }
                            }
                        }
                        .buttonStyle(.bordered)
                        .disabled(saving)
                        if let failure { Text(verbatim: failure).foregroundStyle(.red) }
                    }
                    if let state = item.stateLabel { Text(state) }
                    if let reason = details.reason, !reason.isEmpty { Text(verbatim: reason) }
                    if let days = details.retentionDays { Text("Post retention limit: \(days) days") }
                    if let date = details.date {
                        LabeledContent(dateLabel) { Text(date, format: .dateTime.year().month().day().hour().minute()) }
                    }
                    if let date = details.exportUntil {
                        LabeledContent("Export available until") {
                            Text(date, format: .dateTime.year().month().day().hour().minute())
                        }
                    }
                    if let lost = details.followersLost { Text("Followers lost: \(lost)") }
                    if let lost = details.followingLost { Text("Accounts no longer followed: \(lost)") }
                    if let reference = details.reference {
                        LabeledContent("Reference", value: reference).textSelection(.enabled)
                    }
                    if let post = item.status?.post {
                        Button("View Related Post") { openPost(post.id) }
                    }
                    if let id = details.movedTo ?? item.account?.id, let author {
                        Button("View Profile") { author.open(id) }
                    }
                    if item.type == .autoDeleteLimit {
                        Link(
                            "Post Retention Settings",
                            destination: social.account.origin.appending(path: "settings/account/auto-delete"))
                    }
                    if details.exportUntil != nil {
                        Link(
                            "Export Data", destination: social.account.origin.appending(path: "settings/account/export")
                        )
                    }
                    NotificationActions(item: item, social: social, pending: false)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding()
        }
        .navigationTitle("Notification")
    }

    private var dateLabel: LocalizedStringKey {
        switch item.type {
        case .scheduledStatusFailed: "Scheduled for"
        case .autoDeleteLimit: "Effective from"
        case .moderationNotice, .appealDecided: "Expires"
        default: "Closure date"
        }
    }
}

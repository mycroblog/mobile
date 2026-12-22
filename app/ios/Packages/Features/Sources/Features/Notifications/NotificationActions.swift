import Domain
import Observation
import SwiftUI

/// What the reader answered on the notifications of one screen. The list makes its rows again as it scrolls, so a row
/// only shows this.
@Observable final class NotificationAnswers {
    /// How the action of one notification went.
    @Observable final class Answer {
        fileprivate(set) var working = false
        fileprivate(set) var result: String?
        fileprivate(set) var problem: String?
    }

    /// The request that the reader is asked about before it is declined.
    var declining: NotificationItem?
    @ObservationIgnored private var answers: [String: Answer] = [:]

    subscript(id: String) -> Answer {
        if let answer = answers[id] { return answer }
        let answer = Answer()
        answers[id] = answer
        return answer
    }

    /// Runs `operation`, which gives what to show in place of the action, or nil when the action stays.
    func perform(_ id: String, _ operation: @escaping () async throws -> String?) {
        let answer = self[id]
        guard !answer.working else { return }
        answer.working = true
        answer.problem = nil
        Task {
            defer { answer.working = false }
            do { answer.result = try await operation() } catch { answer.problem = socialError(error) }
        }
    }
}

extension View {
    /// Asks above the list, not in a row of it, before a request is declined.
    func asksToDecline(_ answers: NotificationAnswers, social: SocialModel?) -> some View {
        alert(
            "Decline this request?",
            isPresented: Binding(get: { answers.declining != nil }, set: { if !$0 { answers.declining = nil } }),
            presenting: answers.declining
        ) { item in
            Button("Decline", role: .destructive) {
                guard let social, let action = item.requestAction else { return }
                answers.perform(item.id) {
                    try await social.perform(action(false))
                    return String(localized: "Declined")
                }
            }
            Button("Cancel", role: .cancel) {}
        }
    }
}

/// Request notifications survive an answer. Offer inline answers only for confirmed pending requests.
struct NotificationActions: View {
    let item: NotificationItem
    let social: SocialModel
    let answers: NotificationAnswers
    let pending: Bool
    @Environment(\.posting) private var posting
    @Environment(\.openNotificationRequests) private var requests

    var body: some View {
        let answer = answers[item.id]
        VStack(alignment: .leading) {
            if let result = answer.result {
                Text(verbatim: result).foregroundStyle(.secondary)
            } else if item.type == .follow, let id = item.account?.id {
                followBack(id)
            } else if let action = item.requestAction, pending {
                HStack {
                    Button("Approve") {
                        answers.perform(item.id) {
                            try await social.perform(action(true))
                            return String(localized: "Approved")
                        }
                    }
                    Button("Decline", role: .destructive) { answers.declining = item }
                }
            } else if let id = item.details.draftID, let posting, posting.account.context == social.account.context {
                Button("Edit Draft", systemImage: "square.and.pencil") {
                    answers.perform(item.id) {
                        posting.present(try await social.client.serverDraft(id).draft)
                        return nil
                    }
                }
            } else if let route = item.community, let requests {
                Button {
                    requests.open(.community(route))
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
            if answer.working { ProgressView() }
            if let problem = answer.problem { Text(verbatim: problem).foregroundStyle(.red) }
        }
        .buttonStyle(.bordered)
        .disabled(answer.working)
    }

    @ViewBuilder private func followBack(_ id: String) -> some View {
        switch social.followBack(id) {
        case .offered:
            Button("Follow Back", systemImage: "person.badge.plus") {
                answers.perform(item.id) {
                    try await social.follow(id, enabled: true)
                    return nil
                }
            }
        case .following: Text("Following").foregroundStyle(.secondary)
        case .requested: Text("Requested").foregroundStyle(.secondary)
        case nil: EmptyView()
        }
    }
}

struct NotificationNotice: View {
    let item: NotificationItem
    let social: SocialModel
    let openPost: (String) -> Void
    @Environment(\.openSocial) private var openSocial
    @State private var answers = NotificationAnswers()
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
                    if let id = details.movedTo ?? item.account?.id, let openSocial {
                        Button("View Profile") { openSocial.open(.profile(id)) }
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
                    NotificationActions(item: item, social: social, answers: answers, pending: false)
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

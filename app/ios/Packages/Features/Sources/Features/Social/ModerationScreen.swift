import Domain
import SwiftUI

private func decisionState(_ state: String) -> String {
    switch state {
    case "active": String(localized: "In Effect")
    case "expired": String(localized: "Expired")
    case "lifted": String(localized: "Lifted")
    case "pending": String(localized: "Awaiting Review")
    case "upheld": String(localized: "Decision Upheld")
    case "overturned": String(localized: "Decision Overturned")
    default: String(localized: "Unknown Status")
    }
}

struct ModerationScreen: View {
    let model: SocialModel
    @State private var rows = PagedRows<ModerationDecision>()
    @State private var browserFallback = false

    private func load(_ cursor: String?) async throws -> ItemsPage<ModerationDecision> {
        do {
            let page = try await model.client.moderation(cursor: cursor)
            browserFallback = false
            return page
        } catch {
            if !Task.isCancelled { browserFallback = offersWebStatus(error) }
            throw error
        }
    }
    @State private var selected: ModerationDecision?

    var body: some View {
        CommunityList(
            model: model, symbol: "checkmark.shield", rows: rows, stored: StoredRows(.moderation), load: load
        ) { action in
            VStack(alignment: .leading, spacing: 8) {
                Text(verbatim: action.kind).font(.headline)
                Text(verbatim: action.reason)
                Text("\(decisionState(action.state)) · \(action.issued.formatted())").foregroundStyle(.secondary)
                if let date = action.lifted {
                    Text("Lifted \(date.formatted())")
                } else if let date = action.expires {
                    Text("Expires \(date.formatted())")
                }
                ForEach(Array(action.posts.enumerated()), id: \.element) { index, id in
                    NavigationLink(value: SocialRoute.thread(id)) { Text("Moderated Post \(index + 1)") }
                }
                if let result = action.appeal {
                    AppealSummary(result: result)
                } else if action.canAppeal() {
                    if let deadline = action.deadline { Text("Appeal by \(deadline.formatted())") }
                    Button("Appeal") { selected = action }.buttonStyle(.bordered)
                }
            }
        }
        .navigationTitle("Moderation History")
        .safeAreaInset(edge: .bottom) {
            if browserFallback {
                Link(
                    "Account Status in Browser",
                    destination: model.account.origin.appending(path: "settings/account/status")
                )
                .padding()
            }
        }
        .sheet(item: $selected) { action in
            AppealForm(model: model, action: action, updated: { rows.replace($0) })
        }
    }
}

private func offersWebStatus(_ error: any Error) -> Bool {
    guard let problem = error as? TimelineLoadError else { return false }
    switch problem {
    case .notFound, .unreachable: return true
    case .problem(_, let status): return [401, 403, 404, 410].contains(status) || status >= 500
    case .rateLimited, .invalidAnswer: return false
    }
}

private struct AppealSummary: View {
    let result: AppealResult
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Appeal · \(decisionState(result.state))").font(.headline)
            Text("Submitted \(result.submitted.formatted())")
            if let text = result.text { Text(verbatim: text) }
            if let date = result.decided { Text("Decided \(date.formatted())") }
            if let reason = result.reason { Text(verbatim: reason) }
        }
    }
}

struct AppealForm: View {
    let model: SocialModel
    let action: ModerationDecision?
    let updated: (ModerationDecision) -> Void
    /// The ID of the refusal of a post, when there is no `action`.
    private let refusal: String
    @Environment(\.dismiss) private var dismiss
    @State private var post: String
    @State private var comment = ""
    @State private var key = UUID().uuidString
    @State private var result: AppealResult?
    @State private var error: String?
    @State private var working = false
    @State private var confirming = false
    @State private var asking = false
    @State private var browserFallback = false

    init(model: SocialModel, action: ModerationDecision, updated: @escaping (ModerationDecision) -> Void) {
        self.model = model
        self.action = action
        self.updated = updated
        refusal = ""
        _post = State(initialValue: "")
    }

    /// An appeal against the `refusal` of the text `post`.
    init(model: SocialModel, refusal: String, post: String) {
        self.model = model
        self.refusal = refusal
        action = nil
        updated = { _ in }
        _post = State(initialValue: post)
    }

    /// A submitted appeal leaves nothing to lose.
    private var changed: Bool { result == nil && !comment.isEmpty }
    private var valid: Bool {
        guard !comment.contains("\0"), comment.unicodeScalars.count <= 2000 else { return false }
        if let action {
            return action.canAppeal() && !comment.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
        return !post.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !post.contains("\0") && post.unicodeScalars.count <= 100_000
    }

    var body: some View {
        NavigationStack {
            AlignedForm {
                if let action {
                    Text(verbatim: action.kind).font(.headline)
                    Text(verbatim: action.reason)
                }
                if let result {
                    AppealSummary(result: result)
                    if action == nil, result.state == "overturned" {
                        Text("You can post again. The original post was not published.")
                    }
                } else {
                    Section {
                        if action == nil {
                            TextField("Original post", text: $post, axis: .vertical).lineLimit(3...10)
                        }
                        TextField(
                            action == nil ? LocalizedStringKey("Comment (optional)") : "Reason for appeal",
                            text: $comment, axis: .vertical
                        ).lineLimit(3...8)
                        Text(verbatim: "\(comment.unicodeScalars.count.formatted()) / \(2000.formatted())")
                            .font(.caption)
                            .foregroundStyle(comment.unicodeScalars.count > 2000 ? Color.red : Color.secondary)
                    } footer: {
                        Text("You can appeal once. Moderators will receive the text you submit.")
                    }
                    Button("Submit Appeal") { confirming = true }.disabled(!valid)
                }
                if working { ProgressView() }
                if let error { Text(verbatim: error).foregroundStyle(.red) }
                if browserFallback, let action {
                    Link(
                        "Account Status in Browser",
                        destination: model.account.origin
                            .appending(path: "settings/account/status").appending(component: action.id))
                }
            }
            .disabled(working)
            .navigationTitle(action == nil ? LocalizedStringKey("Refused Post") : "Appeal")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { if changed { asking = true } else { dismiss() } }.disabled(working)
                }
            }
            .discardGuard(changed: changed, sending: working, asking: $asking) { dismiss() }
            .onChange(of: [post, comment]) {
                key = UUID().uuidString
                result = nil
                error = nil
                browserFallback = false
            }
            .task {
                // An appeal sent before is shown instead of the form. Without one the server answers "not found".
                if action == nil, result == nil { result = try? await model.client.hookAppeal(refusal) }
            }
            .confirmationDialog("Submit this appeal?", isPresented: $confirming) {
                Button("Submit Appeal") { Task { await submit() } }
            }
        }
    }

    private func submit() async {
        guard !working, valid else { return }
        working = true
        error = nil
        browserFallback = false
        defer { working = false }
        do {
            if let action {
                let decision = try await model.client.appealAction(action.id, text: comment, key: key)
                result = decision.appeal
                updated(decision)
                if result == nil { dismiss() }
            } else {
                result = try await model.client.appealRefusal(refusal, post: post, comment: comment, key: key)
            }
        } catch {
            self.error = socialError(error)
            browserFallback = action != nil && offersWebStatus(error)
        }
    }
}

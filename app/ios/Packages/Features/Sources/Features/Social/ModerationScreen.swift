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
    default: state
    }
}

struct ModerationScreen: View {
    let model: SocialModel
    @State private var refusal = false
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
        CommunityList(model: model, load: load) { action in
            VStack(alignment: .leading, spacing: 8) {
                Text(verbatim: action.kind).font(.headline)
                Text(verbatim: action.reason)
                Text("\(decisionState(action.state)) · \(action.issued.formatted())").foregroundStyle(.secondary)
                if let date = action.lifted {
                    Text("Lifted \(date.formatted())")
                } else if let date = action.expires {
                    Text("Expires \(date.formatted())")
                }
                ForEach(action.posts, id: \.self) { id in
                    NavigationLink(value: SocialRoute.thread(id)) { Text("Post \(id)") }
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
        .toolbar {
            Button("Refused Post", systemImage: "text.bubble") { refusal = true }
        }
        .sheet(isPresented: $refusal) { AppealForm(model: model, action: nil) }
        .sheet(item: $selected) { AppealForm(model: model, action: $0) }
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
    @Environment(\.dismiss) private var dismiss
    @State private var decision: String
    @State private var post: String
    @State private var comment = ""
    @State private var key = UUID().uuidString
    @State private var result: AppealResult?
    @State private var error: String?
    @State private var working = false
    @State private var confirming = false
    @State private var browserFallback = false

    /// An appeal against `action`, or against the refusal `decision` of the text `post`.
    init(model: SocialModel, action: ModerationDecision?, decision: String = "", post: String = "") {
        self.model = model
        self.action = action
        _decision = State(initialValue: decision)
        _post = State(initialValue: post)
    }

    private var id: String { decision.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool {
        guard !comment.contains("\0"), comment.unicodeScalars.count <= 2000 else { return false }
        if let action {
            return action.canAppeal() && !comment.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
        return UUID(uuidString: id) != nil && !post.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !post.contains("\0") && post.unicodeScalars.count <= 100_000
    }

    var body: some View {
        NavigationStack {
            Form {
                if let action {
                    Text(verbatim: action.kind).font(.headline)
                    Text(verbatim: action.reason)
                } else {
                    Section {
                        TextField("Decision ID", text: $decision)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        Button("Check Appeal") { Task { await submit(check: true) } }
                            .disabled(UUID(uuidString: id) == nil)
                    } footer: {
                        Text("Enter the decision ID from the refusal in your outbox.")
                    }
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
                        Text("\(comment.unicodeScalars.count) / 2,000").font(.caption)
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
            .toolbar { Button("Close") { dismiss() }.disabled(working) }
            .interactiveDismissDisabled(working)
            .onChange(of: [decision, post, comment]) {
                key = UUID().uuidString
                result = nil
                error = nil
                browserFallback = false
            }
            .confirmationDialog("Submit this appeal?", isPresented: $confirming) {
                Button("Submit Appeal") { Task { await submit(check: false) } }
            }
        }
    }

    private func submit(check: Bool) async {
        guard !working, check || valid else { return }
        working = true
        error = nil
        browserFallback = false
        defer { working = false }
        do {
            if let action {
                let updated = try await model.client.appealAction(action.id, text: comment, key: key)
                result = updated.appeal
                model.reload()
                if result == nil { dismiss() }
            } else if check {
                result = try await model.client.hookAppeal(id)
            } else {
                result = try await model.client.appealRefusal(id, post: post, comment: comment, key: key)
            }
        } catch TimelineLoadError.notFound where check {
            self.error = String(localized: "No appeal was found for this decision.")
        } catch {
            self.error = socialError(error)
            browserFallback = action != nil && offersWebStatus(error)
        }
    }
}

import Domain
import SwiftUI

struct ReportButton: View {
    let model: SocialModel
    let target: ReportTarget
    @State private var reporting = false

    var body: some View {
        if model.account.accountID != target.accountID {
            Button(target.label, systemImage: "flag") { reporting = true }
                .sheet(isPresented: $reporting) { ReportScreen(model: model, target: target) }
        }
    }
}

extension ReportTarget {
    fileprivate var label: LocalizedStringKey {
        switch self {
        case .person: "Report Account"
        case .voice: "Report Voice Room"
        case .event: "Report Event"
        }
    }

    fileprivate var title: String {
        switch self {
        case .person(let account): account.handle ?? account.displayName.plainText
        case .voice(_, _, let title), .event(_, _, let title): title
        }
    }
}

struct ReportScreen: View {
    let model: SocialModel
    private let title: LocalizedStringKey
    @Environment(\.dismiss) private var dismiss
    private let original: ReportDraft
    @State private var draft: ReportDraft
    @State private var asking = false
    @State private var posts: [Post]
    @State private var cursor: String?
    @State private var hasMore = true
    @State private var loading = false
    @State private var rules: [ReportRule] = []
    @State private var ruleFailure = false
    @State private var submitting = false
    @State private var sent = false
    @State private var error: String?
    @State private var postFailure: String?
    @State private var key = UUID().uuidString

    init(model: SocialModel, target: ReportTarget, post: Post? = nil) {
        self.model = model
        title = post == nil ? target.label : "Report Post"
        original = ReportDraft(target, post: post)
        _draft = State(initialValue: original)
        _posts = State(initialValue: [post].compactMap { $0 })
    }

    var body: some View {
        NavigationStack {
            AlignedForm {
                Section {
                    Text(verbatim: draft.target.title)
                    Text("Your server’s moderators receive the report. The person you report won’t see who sent it.")
                }
                Section {
                    Picker("Reason", selection: $draft.reason) {
                        Text("Spam").tag(ReportReason.spam)
                        Text("Illegal Content").tag(ReportReason.legal)
                        if !rules.isEmpty { Text("Server Rule Violation").tag(ReportReason.violation) }
                        Text("Other").tag(ReportReason.other)
                    }
                    .onChange(of: draft.reason) { _, _ in draft.rules.removeAll() }
                    if ruleFailure {
                        Button("Could not load server rules. Retry") { Task { await loadRules() } }
                    }
                    if draft.reason == .violation {
                        ForEach(rules) { rule in
                            Toggle(isOn: selected(rule.id, in: $draft.rules)) {
                                Text(verbatim: rule.text)
                                if let hint = rule.hint { Text(verbatim: hint).font(.footnote) }
                            }
                            .disabled(draft.rules.count >= 20 && !draft.rules.contains(rule.id))
                        }
                    }
                }
                if case .person = draft.target { evidence }
                Section {
                    TextField("Optional comment", text: $draft.comment, axis: .vertical).lineLimit(3...12)
                    if let domain = draft.target.remote {
                        Toggle(
                            "Also send the comment and selected posts to \(domain) without my name",
                            isOn: $draft.forward)
                    }
                    if let error { Text(verbatim: error).foregroundStyle(.red) }
                } footer: {
                    let count = draft.comment.unicodeScalars.count
                    Text(verbatim: "\(count.formatted()) / \(1000.formatted())")
                        .foregroundStyle(count > 1000 ? Color.red : Color.secondary)
                }
            }
            .disabled(submitting || sent)
            .navigationTitle(title)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if draft == original { dismiss() } else { asking = true } }.disabled(submitting)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if submitting {
                        ProgressView()
                    } else {
                        Button("Submit", action: submit)
                            .disabled(!draft.valid || draft.target.accountID == model.account.accountID)
                    }
                }
            }
            .discardGuard(changed: draft != original && !sent, sending: submitting, asking: $asking) { dismiss() }
            .alert("Report Sent", isPresented: $sent) { Button("Done") { dismiss() } }
        }
        .task { await loadRules() }
        .task { if case .person = draft.target, cursor == nil { await loadPosts() } }
        .onChange(of: draft) { _, _ in key = UUID().uuidString }
    }

    private var evidence: some View {
        Section("Posts to Include (Up to 20)") {
            ForEach(posts) { item in
                Toggle(isOn: selected(item.id, in: $draft.posts)) { ReportedPost(post: item) }
                    .disabled(draft.posts.count >= 20 && !draft.posts.contains(item.id))
            }
            if let postFailure {
                Text(verbatim: postFailure).foregroundStyle(.secondary)
                Button("Try Again") { Task { await loadPosts() } }
            } else if loading {
                ProgressView().frame(maxWidth: .infinity)
            } else if hasMore {
                Button("Load More Posts") { Task { await loadPosts() } }
            } else if posts.isEmpty {
                Text("No posts to show.").foregroundStyle(.secondary)
            }
        }
    }

    private func selected(_ id: String, in values: Binding<Set<String>>) -> Binding<Bool> {
        Binding(
            get: { values.wrappedValue.contains(id) },
            set: { enabled in
                if enabled { values.wrappedValue.insert(id) } else { values.wrappedValue.remove(id) }
            })
    }

    private func loadRules() async {
        ruleFailure = false
        do { rules = try await model.client.reportRules() } catch { ruleFailure = true }
    }

    private func loadPosts() async {
        guard !loading else { return }
        loading = true
        postFailure = nil
        defer { loading = false }
        do {
            let account = draft.target.accountID
            let page = try await model.client.reportPosts(account: account, cursor: cursor)
            var seen = Set(posts.map(\.id))
            for item in page.items where item.boostedBy == nil && item.post.accountID == account {
                if seen.insert(item.post.id).inserted { posts.append(item.post) }
            }
            cursor = page.nextCursor
            hasMore = cursor != nil
        } catch { if !Task.isCancelled { postFailure = socialError(error) } }
    }

    private func submit() {
        guard !submitting, !sent else { return }
        submitting = true
        error = nil
        Task {
            defer { submitting = false }
            do {
                try await model.client.report(draft, key: key)
                sent = true
            } catch { self.error = socialError(error) }
        }
    }
}

/// Enough of a post to recognise it. A filtered or warned post shows its label, never what is behind it.
private struct ReportedPost: View {
    let post: Post
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 44

    private var hidden: Bool { post.filterLabel != nil || post.displayedWarning != nil || post.isSensitive }

    var body: some View {
        HStack(alignment: .top) {
            if !hidden, let media = post.media.first, let preview = media.preview {
                Color.clear
                    .frame(width: size, height: size)
                    .overlay { MotionImage(url: preview) { Color.secondary.opacity(0.1) } }
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 2) {
                let text = post.filterLabel ?? post.displayedWarning?.plainText ?? post.content.plainText
                if !text.isEmpty {
                    Text(verbatim: String(text.prefix(150))).lineLimit(3)
                } else if post.media.isEmpty {
                    Text("Post without text")
                } else {
                    Text("Post with attachments (\(post.media.count))")
                }
                Text(post.createdAt, format: .dateTime.year().month().day().hour().minute())
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

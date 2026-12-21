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
    @State private var draft: ReportDraft
    @State private var posts: [Post]
    @State private var cursor: String?
    @State private var hasMore = true
    @State private var loading = false
    @State private var rules: [ReportRule] = []
    @State private var ruleFailure = false
    @State private var submitting = false
    @State private var sent = false
    @State private var error: String?
    @State private var key = UUID().uuidString

    init(model: SocialModel, target: ReportTarget, post: Post? = nil) {
        self.model = model
        title = post == nil ? target.label : "Report Post"
        _draft = State(initialValue: ReportDraft(target, post: post))
        _posts = State(initialValue: [post].compactMap { $0 })
    }

    var body: some View {
        NavigationStack {
            Form {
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
                    Text("Up to 1,000 characters.")
                }
            }
            .disabled(submitting || sent)
            .navigationTitle(title)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(submitting) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Submit", action: submit)
                        .disabled(submitting || !draft.valid || draft.target.accountID == model.account.accountID)
                }
            }
            .alert("Report Sent", isPresented: $sent) { Button("Done") { dismiss() } }
        }
        .interactiveDismissDisabled(submitting)
        .task { await loadRules() }
        .onChange(of: draft) { _, _ in key = UUID().uuidString }
    }

    private var evidence: some View {
        Section("Posts to Include (Up to 20)") {
            ForEach(posts) { item in
                let text = item.filterLabel ?? item.contentWarning?.plainText ?? item.content.plainText
                Toggle(isOn: selected(item.id, in: $draft.posts)) {
                    Text(verbatim: text.isEmpty ? item.id : String(text.prefix(150)))
                    Text(item.createdAt, style: .date).font(.footnote)
                }
                .disabled(draft.posts.count >= 20 && !draft.posts.contains(item.id))
            }
            if hasMore {
                Button("Load More Posts") { Task { await loadPosts() } }.disabled(loading)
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
        error = nil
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
        } catch { self.error = socialError(error) }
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

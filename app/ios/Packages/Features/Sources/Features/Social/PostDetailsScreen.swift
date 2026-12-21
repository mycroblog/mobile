import Domain
import SwiftUI

enum PostDetail: String, Identifiable {
    case reactions, history, quotes, translation, policy

    var id: String { rawValue }

    var title: LocalizedStringKey {
        switch self {
        case .reactions: "Reactions"
        case .history: "Edit History"
        case .quotes: "Quotes"
        case .translation: "Translate"
        case .policy: "Interaction Settings"
        }
    }
}

struct PostDetailsScreen: View {
    let kind: PostDetail
    let model: SocialModel
    let post: Post
    let open: (String) -> Void
    let profile: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var language = Locale.preferredLanguages.first ?? "en"
    @State private var entries: [PostDetailEntry] = []
    @State private var cursor: String?
    @State private var loading = false
    @State private var loaded = false
    @State private var error: String?
    @State private var revokeID: String?
    @State private var confirming = false

    var body: some View {
        NavigationStack {
            Group {
                if kind == .policy {
                    PostPolicyForm(post: post, model: model)
                } else {
                    results
                }
            }
            .navigationTitle(kind.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
        }
    }

    private var results: some View {
        List {
            if kind == .translation {
                Section {
                    TextField("Language code", text: $language)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Button("Translate") { Task { await load() } }
                        .disabled(loading || !(1...35).contains(target.count))
                } footer: {
                    Text("Your server may send the text to a translation provider. Monthly limits apply.")
                }
            }
            ForEach(entries.indices, id: \.self) { index in
                row(entries[index])
            }
            if loading {
                ProgressView()
            } else if let error {
                Text(verbatim: error).foregroundStyle(.red)
                if kind != .translation { Button("Try Again") { Task { await load() } } }
            } else if cursor != nil {
                Button("Load More") { Task { await load() } }
            } else if loaded, entries.isEmpty {
                Text("Nothing to show").foregroundStyle(.secondary)
            }
        }
        .task {
            if kind != .translation { await load() }
        }
        .confirmationDialog("Remove your post from this quote?", isPresented: $confirming) {
            Button("Revoke Approval", role: .destructive) {
                if let revokeID { Task { await revoke(revokeID) } }
            }
        }
    }

    private var target: String { language.trimmingCharacters(in: .whitespacesAndNewlines) }

    @ViewBuilder private func row(_ entry: PostDetailEntry) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let id = entry.postID {
                Button {
                    dismiss()
                    open(id)
                } label: {
                    Text(verbatim: entry.title)
                }
            } else if let id = entry.profileID {
                Button {
                    dismiss()
                    profile(id)
                } label: {
                    HStack {
                        if let reaction = entry.reaction { ReactionGlyph(reaction: reaction) }
                        Text(verbatim: entry.title)
                    }
                }
            } else if !entry.title.isEmpty {
                Text(verbatim: entry.title).font(.headline)
            }
            if let date = entry.date {
                Text(date, format: .dateTime.year().month().day().hour().minute().second())
                    .font(.caption).foregroundStyle(.secondary)
            }
            if !entry.warning.isEmpty {
                DisclosureGroup {
                    Text(verbatim: entry.body)
                } label: {
                    Text(verbatim: entry.warning)
                }
                .id(entry.body)
            } else if !entry.body.isEmpty {
                Text(verbatim: entry.body)
            }
            if entry.approved {
                Button("Revoke Approval", role: .destructive) {
                    revokeID = entry.postID
                    confirming = true
                }.disabled(loading)
            }
        }
        .buttonStyle(.borderless)
    }

    private func load() async {
        guard !loading else { return }
        let request: PostDetailRequest
        switch kind {
        case .translation: request = .translation(target)
        case .history: request = .history
        case .reactions: request = .reactions
        case .quotes: request = .quotes
        case .policy: return
        }
        loading = true
        error = nil
        defer { loading = false }
        do {
            let page = try await model.client.details(post.id, request: request, cursor: cursor)
            try Task.checkCancellation()
            if cursor == nil { entries = page.entries } else { entries += page.entries }
            cursor = page.nextCursor
            loaded = true
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    private func revoke(_ id: String) async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            try await model.client.revokeQuote(post.id, quoteID: id)
            entries.removeAll { $0.postID == id }
            model.reload()
        } catch { self.error = socialError(error) }
    }
}

private struct PostPolicyForm: View {
    let post: Post
    let model: SocialModel
    @Environment(\.dismiss) private var dismiss
    @State private var kind = "reply"
    @State private var rule = PostRule(automatic: .nobody)
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        Form {
            Picker("Interaction", selection: $kind) {
                Text("Replies").tag("reply")
                if post.visibility != .direct && post.visibility != .private {
                    Text("Boosts").tag("announce")
                    Text("Quotes").tag("quote")
                }
            }
            .onChange(of: kind, initial: true) { _, value in
                if let stored = post.actions?.rules?[value] { rule = stored }
            }
            Section {
                Picker("Allow automatically", selection: $rule.automatic) {
                    ForEach(PostRule.Audience.allCases, id: \.self) { audience in
                        Text(audience.title).tag(audience)
                    }
                }.onChange(of: rule.automatic) {
                    if let manual = rule.manual, !rule.wider.contains(manual) { rule.manual = nil }
                }
                if !rule.wider.isEmpty {
                    Picker("Require approval", selection: $rule.manual) {
                        Text("No additional audience").tag(nil as PostRule.Audience?)
                        ForEach(rule.wider, id: \.self) { audience in
                            Text(audience.title).tag(Optional(audience))
                        }
                    }
                }
            } footer: {
                Text("Existing approvals remain. Mentioned accounts can always reply.")
            }
            if let error { Text(verbatim: error).foregroundStyle(.red) }
            Button("Save") {
                saving = true
                Task {
                    defer { saving = false }
                    do {
                        try await model.apply(.policy(kind, rule), to: post)
                        dismiss()
                    } catch { self.error = socialError(error) }
                }
            }.disabled(post.actions?.rules?[kind] == rule)
        }
        .disabled(saving)
    }
}

extension PostRule.Audience {
    var title: LocalizedStringKey {
        switch self {
        case .nobody: "Only me"
        case .mentioned: "Mentioned accounts"
        case .followers: "Followers and mentions"
        case .everyone: "Everyone who can see this post"
        }
    }
}

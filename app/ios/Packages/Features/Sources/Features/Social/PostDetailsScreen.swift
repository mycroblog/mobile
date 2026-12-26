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
    @State private var language = LanguageNames.preferred.first ?? "en"
    /// The language of the translation on screen.
    @State private var translated: String?
    /// The reaction whose accounts are shown, or nil for all of them.
    @State private var filter: String?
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
        .presentsPosts(as: model)
        // The window presents the viewer, which it cannot do over this sheet.
        .environment(\.openMedia, nil)
    }

    private var results: some View {
        AlignedList {
            if kind == .translation {
                Section {
                    LanguagePicker(title: "Translate To", language: $language)
                } footer: {
                    Text("Your server may send the text to a translation provider. Monthly limits apply.")
                }
            }
            if reactions.count > 1 { filters }
            ForEach(Array(shown.enumerated()), id: \.offset) { _, entry in
                row(entry)
            }
            if entries.isEmpty, let error {
                SocialFailure(message: error) { Task { await load() } }
            } else if entries.isEmpty, loading {
                ProgressView().listState(.below)
            } else if entries.isEmpty, loaded {
                EmptyList(title: "Nothing to Show", symbol: "tray", place: .below)
            } else if !entries.isEmpty {
                OlderPages(
                    hasOlder: cursor != nil, loading: loading, failure: error, page: entries.count
                ) { await load() }
            }
        }
        .task(id: language) {
            if kind == .translation ? translated != language : !loaded { await load() }
        }
        .confirmationDialog("Remove your post from this quote?", isPresented: $confirming) {
            Button("Revoke Approval", role: .destructive) {
                if let revokeID { Task { await revoke(revokeID) } }
            }
        }
    }

    /// The reactions among the entries, in the order they came.
    private var reactions: [PostReaction] {
        var names = Set<String>()
        return entries.compactMap(\.reaction).filter { names.insert($0.name).inserted }
    }

    private var shown: [PostDetailEntry] {
        guard let filter else { return entries }
        return entries.filter { $0.reaction?.name == filter }
    }

    private var filters: some View {
        ScrollView(.horizontal) {
            HStack {
                Button("All") { filter = nil }
                    .tint(filter == nil ? Color.accentColor : Color.secondary)
                    .accessibilityAddTraits(filter == nil ? .isSelected : [])
                ForEach(reactions) { reaction in
                    Button {
                        filter = reaction.name
                    } label: {
                        ReactionGlyph(reaction: reaction)
                    }
                    .tint(filter == reaction.name ? Color.accentColor : Color.secondary)
                    .accessibilityLabel(Text(verbatim: reaction.name))
                    .accessibilityAddTraits(filter == reaction.name ? .isSelected : [])
                }
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.capsule)
            .controlSize(.large)
        }
        .scrollIndicators(.hidden)
    }

    @ViewBuilder private func row(_ entry: PostDetailEntry) -> some View {
        if let account = entry.account {
            Button {
                dismiss()
                profile(account.id)
            } label: {
                PersonRow(account: account) {
                    if let reaction = entry.reaction { ReactionGlyph(reaction: reaction) }
                }
            }
            .buttonStyle(.plain)
            .menuRowSeparator()
        } else if let quote = entry.quote {
            QuoteRow(model: model, item: quote) { id in
                dismiss()
                open(id)
            }
            if entry.approved {
                Button("Revoke Approval", role: .destructive) {
                    revokeID = quote.post.id
                    confirming = true
                }
                .disabled(loading)
            }
        } else {
            text(entry)
        }
    }

    /// A version of the post, or its translation.
    private func text(_ entry: PostDetailEntry) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if let translation = entry.translation {
                Text(verbatim: translation.title).font(.headline)
                if let provider = translation.provider {
                    Text("Translated by \(provider)").font(.caption).foregroundStyle(.secondary)
                }
            } else if !entry.title.isEmpty {
                EmojiText(entry.title).font(.headline)
            }
            if let date = entry.date {
                Text(date, format: .dateTime.year().month().day().hour().minute().second())
                    .font(.caption).foregroundStyle(.secondary)
            }
            if !entry.warning.isEmpty {
                DisclosureGroup {
                    EmojiText(entry.body).textSelection(.enabled)
                } label: {
                    EmojiText(entry.warning)
                }
                .id(entry.body)
            } else if !entry.body.isEmpty {
                EmojiText(entry.body).textSelection(.enabled)
            }
        }
    }

    private func load() async {
        let request: PostDetailRequest
        switch kind {
        case .translation: request = .translation(language)
        case .history: request = .history
        case .reactions: request = .reactions
        case .quotes: request = .quotes
        case .policy: return
        }
        // Another language replaces the translation that is under way; its task was canceled.
        guard !loading || kind == .translation else { return }
        if kind == .translation {
            entries = []
            cursor = nil
        }
        loading = true
        error = nil
        do {
            let page = try await model.client.details(post.id, request: request, cursor: cursor)
            guard !Task.isCancelled else { return stopped() }
            if cursor == nil { entries = page.entries } else { entries += page.entries }
            cursor = page.nextCursor
            loaded = true
            if case .translation(let done) = request { translated = done }
        } catch {
            guard !Task.isCancelled else { return stopped() }
            self.error = socialError(error)
        }
        loading = false
    }

    private func stopped() {
        // The next translation has already taken over the indicator.
        if kind != .translation { loading = false }
    }

    private func revoke(_ id: String) async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            try await model.client.revokeQuote(post.id, quoteID: id)
            entries.removeAll { $0.quote?.post.id == id }
            model.reload()
        } catch { self.error = socialError(error) }
    }
}

/// A quoting post as the timelines show it.
private struct QuoteRow: View {
    let model: SocialModel
    let item: TimelineItem
    let open: (String) -> Void

    var body: some View {
        PostView(
            item: item, isContentOpen: model.openedContentWarnings.contains(item.post.id),
            isMediaShown: model.shownMedia.contains(item.post.id),
            toggleContent: { model.toggleContentWarning(of: item.post.id) },
            toggleMedia: { model.toggleMedia(of: item.post.id) }, open: { open(item.post.id) },
            openRelated: open
        )
        .buttonStyle(.borderless)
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
        AlignedForm {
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

extension PostTranslation {
    /// The languages it was translated from and to, or only the latter when the server does not know the former.
    var title: String {
        let target = LanguageNames.name(of: target)
        guard knowsSource else { return String(localized: "Translated to \(target)") }
        let source = LanguageNames.name(of: source)
        return String(localized: "\(source) to \(target)")
    }
}

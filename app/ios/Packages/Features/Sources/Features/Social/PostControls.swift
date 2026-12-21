import Domain
import SwiftUI

/// The focused post is the original even when the reader arrived through a boost.
struct SocialPostControls: View {
    let model: SocialModel
    let item: TimelineItem
    let open: (String) -> Void
    @Environment(\.posting) private var posting
    @State private var detail: PostDetail?
    @State private var reacting = false
    @State private var emoji = ""
    let contentVisible: Bool
    @Environment(\.openAuthor) private var openAuthor
    @Environment(\.openVoiceRoom) private var openVoiceRoom
    @State private var editing = false
    @State private var reporting = false
    @State private var deleting = false
    @State private var updating = false
    @State private var error: String?

    private var post: Post { item.post }
    private var pending: PendingSocialItem? { model.pending(.favourite(post, enabled: true)) }
    private var favourite: Bool { pending?.enabled ?? (post.actions?.favourited == true) }
    private var boosted: Bool { post.actions?.boosted == true }
    private var saved: Bool { post.actions?.bookmarked == true }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if contentVisible, let room = post.voiceRoomID, let openVoiceRoom {
                Button("Open Voice Room", systemImage: "headphones") { openVoiceRoom.open(room) }
            }
            if contentVisible, let poll = post.poll, poll.accepts([0]) {
                PollBallot(poll: poll) { choices in
                    act(.vote(poll: poll.id, choices: choices))
                }
                .id(poll.id)
                .disabled(updating)
            }
            HStack {
                buttons
            }
            .labelStyle(.iconOnly)
            .buttonStyle(.bordered)
            .disabled(updating)
            if updating { ProgressView() }
            if let pending { PendingActionRow(model: model, item: pending) }
            if let error { Text(verbatim: error).foregroundStyle(.red) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.bottom)
        .confirmationDialog("Delete this post?", isPresented: $deleting) {
            Button("Delete Post", role: .destructive) {
                perform { try await model.delete(post.id) }
            }
        }
        .sheet(item: $detail) { kind in
            PostDetailsScreen(kind: kind, model: model, post: post, open: open) { openAuthor?.open($0) }
        }
        .alert("React", isPresented: $reacting) {
            TextField("Emoji or custom emoji name", text: $emoji)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            Button("React") { act(.react(trimmedEmoji)) }
                .disabled(trimmedEmoji.isEmpty || trimmedEmoji.count > 130 || pending != nil)
            Button("Remove Reaction", role: .destructive) { act(.unreact) }.disabled(pending != nil)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("A reaction replaces your favourite or previous reaction.")
        }
        .sheet(isPresented: $editing) { EditPost(model: model, post: post) }
        .sheet(isPresented: $reporting) { ReportScreen(model: model, target: .person(item.author), post: post) }
    }

    @ViewBuilder private var buttons: some View {
        Button(
            favourite ? LocalizedStringKey("Remove Favourite") : "Favourite",
            systemImage: favourite ? "star.fill" : "star"
        ) {
            perform { try await model.favourite(post, enabled: !favourite) }
        }
        .disabled(pending != nil)
        if post.eventID == nil {
            if boosted || post.canBoost(by: model.account.accountID) {
                Button(
                    boosted ? LocalizedStringKey("Undo Boost") : "Boost",
                    systemImage: boosted ? "repeat.circle.fill" : "repeat"
                ) {
                    act(boosted ? .unboost : .boost)
                }
            }
            Button(
                saved ? LocalizedStringKey("Remove Bookmark") : "Bookmark",
                systemImage: saved ? "bookmark.fill" : "bookmark"
            ) {
                act(saved ? .unbookmark : .bookmark)
            }
        }
        Button("View Profile", systemImage: "person.crop.circle") { openAuthor?.open(item.author.id) }
        Menu {
            if contentVisible, let url = post.url { ShareLink(item: url) }
            moreActions
            if item.author.id == model.account.accountID {
                if post.article != nil {
                    EditArticleButton(model: model, post: post)
                } else if post.poll == nil && post.omittedMediaCount == 0
                    && post.unshownParts?.contains(.article) != true
                {
                    Button("Edit Post", systemImage: "pencil") { editing = true }
                }
                Button("Delete Post", systemImage: "trash", role: .destructive) { deleting = true }
            } else {
                Button("Report Post", systemImage: "flag") { reporting = true }
            }
        } label: {
            Label("More Actions", systemImage: "ellipsis.circle")
        }
    }

    private var trimmedEmoji: String { emoji.trimmingCharacters(in: .whitespacesAndNewlines) }

    @ViewBuilder private var moreActions: some View {
        let own = item.author.id == model.account.accountID
        Button("React", systemImage: "face.smiling") {
            emoji = post.actions?.reaction ?? ""
            reacting = true
        }.disabled(pending != nil)
        Button("Reactions", systemImage: "person.2") { detail = .reactions }
        if post.actions?.muted == true {
            Button("Unmute Thread", systemImage: "bell") { act(.unmuteThread) }
        } else {
            Button("Mute Thread", systemImage: "bell.slash") { act(.muteThread) }
        }
        if contentVisible {
            Button("Translate", systemImage: "translate") { detail = .translation }
            Button("Edit History", systemImage: "clock.arrow.circlepath") { detail = .history }
        }
        if post.eventID == nil {
            if own {
                if post.actions?.rules != nil {
                    Button("Interaction Settings", systemImage: "person.2.badge.gearshape") { detail = .policy }
                }
                if post.actions?.pinned == true {
                    Button("Unpin from Profile", systemImage: "pin.slash") { act(.unpin) }
                } else if post.visibility != .direct {
                    Button("Pin to Profile", systemImage: "pin") { act(.pin) }
                }
                Button("Quotes", systemImage: "quote.bubble") { detail = .quotes }
            }
            if let posting, posting.account.context == model.account.context, post.actions?.allowsQuote == true,
                post.visibility != .direct, own || post.visibility != .private
            {
                Button("Quote Post", systemImage: "quote.opening") { posting.openQuote(item) }
            }
            if contentVisible, let id = post.actions?.quotedPostID {
                switch post.actions?.quoteState {
                case "muted_account": Button("View Quoted Post from Muted Account") { open(id) }
                case "blocked_domain": Button("View Quoted Post from Muted Domain") { open(id) }
                default: Button("View Quoted Post", systemImage: "text.quote") { open(id) }
                }
            }
        }
    }

    private func act(_ action: PostAction) {
        perform { try await model.apply(action, to: post) }
    }

    private func perform(_ operation: @escaping @MainActor () async throws -> Void) {
        guard !updating else { return }
        updating = true
        error = nil
        Task {
            defer { updating = false }
            do { try await operation() } catch { self.error = socialError(error) }
        }
    }
}

struct PendingActionRow: View {
    let model: SocialModel
    let item: PendingSocialItem
    @State private var error: String?

    private var title: LocalizedStringKey {
        switch item.action {
        case .favourite(_, let enabled): enabled ? "Favourite" : "Remove Favourite"
        case .follow(_, let enabled): enabled ? "Follow" : "Unfollow"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if item.failed {
                Label("Unsent · \(Text(title))", systemImage: "exclamationmark.circle").foregroundStyle(.red)
                if let reason = item.reason { Text(verbatim: reason).font(.footnote) }
                HStack {
                    Button("Retry") { update(retry: true) }
                    Button("Discard", role: .destructive) { update(retry: false) }
                }
                .buttonStyle(.bordered)
            } else {
                Label("Sending · \(Text(title))", systemImage: "paperplane").foregroundStyle(.secondary)
            }
            if let error { Text(verbatim: error).foregroundStyle(.red) }
        }
    }

    private func update(retry: Bool) {
        guard let outbox = model.outbox else { return }
        Task {
            do {
                if retry { try await outbox.retry(item.id) } else { try await outbox.discard(item.id) }
            } catch { self.error = socialError(error) }
        }
    }
}

struct PollSummary: View {
    let poll: PostPoll

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(poll.options.indices, id: \.self) { index in
                HStack {
                    if poll.ownVotes.contains(index) {
                        Image(systemName: "checkmark.circle.fill").accessibilityLabel("Your choice")
                    }
                    Text(verbatim: poll.options[index].title)
                    Spacer()
                    if let count = poll.options[index].votes { Text(count, format: .number) }
                }
            }
            Text("\(poll.votes) votes").font(.caption)
            if poll.expired { Text("Poll closed").font(.caption) }
        }
    }
}

private struct PollBallot: View {
    let poll: PostPoll
    let submit: ([Int]) -> Void
    @State private var choices: Set<Int> = []

    var body: some View {
        VStack(alignment: .leading) {
            ForEach(poll.options.indices, id: \.self) { index in
                Button {
                    if choices.contains(index) {
                        choices.remove(index)
                    } else if poll.multiple {
                        choices.insert(index)
                    } else {
                        choices = [index]
                    }
                } label: {
                    Label(
                        poll.options[index].title,
                        systemImage: choices.contains(index) ? "checkmark.circle.fill" : "circle")
                }
                .accessibilityAddTraits(choices.contains(index) ? .isSelected : [])
            }
            Button("Vote") {
                if poll.accepts(choices) { submit(choices.sorted()) }
            }
            .buttonStyle(.borderedProminent)
            .disabled(!poll.accepts(choices))
        }
    }
}

private struct EditPost: View {
    let model: SocialModel
    let post: Post
    @Environment(\.dismiss) private var dismiss
    @State private var source = PostSource(text: "", warning: "", language: "")
    @State private var loaded = false
    @State private var updating = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                if loaded {
                    TextField("Post text", text: $source.text, axis: .vertical).lineLimit(3...14)
                    TextField("Content warning", text: $source.warning, axis: .vertical)
                    TextField("Language", text: $source.language).textInputAutocapitalization(.never)
                    if let error { Text(verbatim: error).foregroundStyle(.red) }
                } else if let error {
                    SocialFailure(message: error) { Task { await load() } }
                } else {
                    ProgressView()
                }
            }
            .disabled(updating)
            .navigationTitle("Edit Post")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(updating) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .disabled(
                            !loaded || updating || source.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .interactiveDismissDisabled(updating)
        .task { if !loaded { await load() } }
    }

    private func load() async {
        error = nil
        do {
            source = try await model.client.source(post.id)
            loaded = true
        } catch {
            if !Task.isCancelled { self.error = socialError(error) }
        }
    }

    private func save() {
        updating = true
        Task {
            defer { updating = false }
            do {
                try await model.apply(.edit(source), to: post)
                dismiss()
            } catch { self.error = socialError(error) }
        }
    }
}

import Domain
import SwiftUI
import UIKit

/// The same actions on the list and in the thread, always targeting the original post.
struct SocialPostControls: View {
    let model: SocialModel
    let item: TimelineItem
    let open: (String) -> Void
    @Environment(\.posting) private var posting
    @State private var detail: PostDetail?
    @State private var reacting = false
    let contentVisible: Bool
    @ScaledMetric private var targetSize: CGFloat = 44
    @State private var confirmed: Post?
    @Environment(\.openAuthor) private var openAuthor
    @Environment(\.openVoiceRoom) private var openVoiceRoom
    @State private var editing = false
    @State private var choosingMute = false
    @State private var mutedHost: String?
    @State private var reporting = false
    @State private var blockingAuthor = false
    @State private var deleting = false
    @State private var redrafting = false
    @State private var updating = false
    @State private var error: String?

    private var post: Post { confirmed ?? item.post }
    private var writer: Posting? {
        posting.flatMap { $0.account.context == model.account.context ? $0 : nil }
    }
    private var pending: PendingSocialItem? { model.pending(.favourite(post, enabled: true)) }
    private var favourite: Bool { pending?.enabled ?? (post.actions?.favourited == true) }
    private var boosted: Bool { post.actions?.boosted == true || post.actions?.pendingBoost == true }
    private var saved: Bool { post.actions?.bookmarked == true }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            if contentVisible, let room = post.voiceRoomID, let openVoiceRoom {
                Button("Open Voice Room", systemImage: "headphones") { openVoiceRoom.open(room) }
            }
            // The post itself shows a poll that takes no vote from the reader. This one turns into its results here.
            if contentVisible, item.post.poll?.isOpen() == true, let poll = post.poll {
                PollView(poll: poll) { choices in act(.vote(poll: poll.id, choices: choices)) }
                    .id(poll.id)
                    .disabled(updating)
                    .padding(.vertical, 4)
            }
            if contentVisible, !post.reactions.isEmpty {
                PostReactions(post: post, send: act)
                    .disabled(updating || pending != nil)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 0) { buttons }
                ReactionLayout { buttons }
            }
            .buttonStyle(.borderless)
            .labelStyle(.iconOnly)
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .disabled(updating)
            // The targets are taller than the room the row takes: they reach into the margins above and below it.
            .padding(.vertical, -5)
            if post.actions?.approval == "pending" { Text("Waiting for the author to approve your reply.") }
            if post.actions?.approval == "rejected" { Text("The author declined your reply.") }
            if post.actions?.pendingBoost == true {
                Text("Boost awaiting approval.")
            } else if post.actions?.requiresBoostApproval == true && !boosted {
                Text("A boost needs approval from the author.")
            }
            if updating { ProgressView() }
            if let pending, pending.failed { PendingActionRow(model: model, item: pending) }
            if let error { Text(verbatim: error).foregroundStyle(.red) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.bottom, 4)
        .onChange(of: item.post) { confirmed = nil }
        .confirmationDialog("Delete this post?", isPresented: $deleting) {
            Button("Delete Post", role: .destructive) {
                perform { try await model.delete(post.id) }
            }
        }
        .confirmationDialog(
            "Delete this post and start a new draft?", isPresented: $redrafting, titleVisibility: .visible
        ) {
            Button("Delete and Redraft", role: .destructive) {
                guard let posting, posting.account.context == model.account.context else { return }
                perform {
                    var draft: PostDraft
                    if post.article != nil {
                        draft = try await model.client.articleSource(post)
                        draft.editingArticleID = nil
                        draft.separateDraft = true
                        draft.rules = post.actions?.rules ?? [:]
                    } else {
                        draft = PostComposer.redraft(post, source: try await model.client.source(post.id))
                    }
                    // Make the copy durable before asking the server to remove the original.
                    try posting.outbox.save(draft, in: model.account.context)
                    try await model.delete(post.id)
                    posting.present(draft)
                }
            }
        } message: {
            Text("Boosts and favourites will be lost. The copy stays in your drafts until you publish it.")
        }
        .sheet(item: $detail) { kind in
            PostDetailsScreen(kind: kind, model: model, post: post, open: open) { openAuthor?.open($0) }
        }
        .sheet(isPresented: $reacting) {
            EmojiPicker(client: model.client, forReaction: true) { emoji in act(.react(emoji)) }
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $editing) { EditPost(model: model, post: post) }
        .sheet(isPresented: $choosingMute) {
            AccountMuteSheet(handle: item.author.handle ?? item.author.displayName.plainText, apply: changeAuthor)
        }
        .modifier(MuteServerConfirmation(model: model, host: $mutedHost))
        .confirmationDialog("Block this account and end any mutual follows?", isPresented: $blockingAuthor) {
            Button("Block", role: .destructive) { changeAuthor(.block) }
        }
        .sheet(isPresented: $reporting) { ReportScreen(model: model, target: .person(item.author), post: post) }
    }

    /// An action that the post does not allow keeps its place, dimmed, so that each one stays where the reader expects it.
    private func action(
        _ name: LocalizedStringKey, _ symbol: String, count: Int? = nil, active: Bool = false, allowed: Bool = true,
        perform: @escaping () -> Void
    ) -> some View {
        Button(action: perform) {
            HStack(spacing: 4) {
                Image(systemName: symbol)
                if let count, count > 0 {
                    Text(count, format: .number.notation(.compactName)).font(.caption).monospacedDigit()
                }
            }
            .foregroundStyle(active ? Color.accentColor : Color.secondary)
            .opacity(allowed ? 1 : 0.4)
            .frame(
                minWidth: max(targetSize, 44), maxWidth: .infinity, minHeight: max(targetSize, 44), alignment: .leading
            )
            .contentShape(Rectangle())
        }
        .disabled(!allowed)
        .accessibilityLabel(Text(name))
        .accessibilityValue(Text(verbatim: count.map { String($0) } ?? ""))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    /// What answers the post, by its weight: a reply, passing it on, then the lighter ones. The rest is in the menu.
    @ViewBuilder private var buttons: some View {
        let mayReply =
            writer != nil && post.actions?.allowsReply != false && post.unshownParts?.contains(.eventBoard) != true
        action("Reply", "arrowshape.turn.up.left", count: post.counts.replies, allowed: mayReply) {
            writer?.open(item, false)
        }
        .accessibilityIdentifier("reply-\(post.id)")
        action(
            boosted ? "Undo Boost" : "Boost", "arrow.2.squarepath", count: post.counts.boosts, active: boosted,
            allowed: boosted || post.canBoost(by: model.account.accountID)
        ) {
            act(boosted ? .unboost : .boost)
        }
        action(
            favourite ? "Remove Favourite" : "Favourite", favourite ? "star.fill" : "star",
            count: post.counts.favourites, active: favourite
        ) {
            perform { try await model.favourite(post, enabled: !favourite) }
        }.disabled(pending != nil)
        action("React", "face.smiling", active: post.actions?.reaction != nil) { reacting = true }
            .accessibilityIdentifier("react-\(post.id)")
            .disabled(pending != nil)
        Menu {
            if let writer, post.canQuote(by: model.account.accountID) {
                Button("Quote Post", systemImage: "quote.opening") { writer.openQuote(item) }
                    .accessibilityIdentifier("quote-\(post.id)")
            }
            if post.eventID == nil {
                Button(
                    saved ? LocalizedStringKey("Remove Bookmark") : "Bookmark",
                    systemImage: saved ? "bookmark.fill" : "bookmark"
                ) {
                    act(saved ? .unbookmark : .bookmark)
                }
            }
            Button("View Profile", systemImage: "person.crop.circle") { openAuthor?.open(item.author.id) }
            if contentVisible, let url = post.url, ["https", "http"].contains(url.scheme?.lowercased() ?? "") {
                ShareLink(item: url)
                Button("Copy Link", systemImage: "doc.on.doc") { UIPasteboard.general.url = url }
                Link(destination: url) { Label("Open Original", systemImage: "safari") }
            }
            moreActions
            if item.author.id == model.account.accountID {
                if post.article != nil {
                    EditArticleButton(model: model, post: post)
                } else if post.poll == nil && post.omittedMediaCount == 0
                    && post.unshownParts?.contains(.article) != true
                {
                    Button("Edit Post", systemImage: "pencil") { editing = true }
                }
                if posting != nil && post.omittedMediaCount == 0 && post.unshownParts?.contains(.article) != true {
                    Button("Delete and Redraft", systemImage: "arrow.uturn.backward", role: .destructive) {
                        redrafting = true
                    }
                }
                Button("Delete Post", systemImage: "trash", role: .destructive) { deleting = true }
            } else {
                Button("Mute Author", systemImage: "speaker.slash") { choosingMute = true }
                MuteServerButton(model: model, account: item.author, host: $mutedHost)
                Button("Block Author", systemImage: "nosign", role: .destructive) { blockingAuthor = true }
                Button("Report Post", systemImage: "flag") { reporting = true }
            }
        } label: {
            Label("More Actions", systemImage: "ellipsis")
                .frame(minWidth: max(targetSize, 44), minHeight: max(targetSize, 44), alignment: .trailing)
                .contentShape(Rectangle())
        }
        .accessibilityIdentifier("more-\(post.id)")
    }

    @ViewBuilder private var moreActions: some View {
        let own = item.author.id == model.account.accountID
        if post.actions?.reaction != nil {
            Button("Remove Reaction", role: .destructive) { act(.unreact) }.disabled(pending != nil)
        }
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
            if contentVisible, post.quote == nil, let id = post.actions?.quotedPostID {
                switch post.actions?.quoteState {
                case "muted_account": Button("View Quoted Post from Muted Account") { open(id) }
                case "blocked_domain": Button("View Quoted Post from Muted Domain") { open(id) }
                default: Button("View Quoted Post", systemImage: "text.quote") { open(id) }
                }
            }
        }
    }

    private func changeAuthor(_ action: RelationshipAction) {
        perform {
            _ = try await model.client.changeRelationship(item.author.id, action: action)
            await model.changed(.relationship)
        }
    }

    private func act(_ action: PostAction) {
        perform { confirmed = try await model.apply(action, to: post) }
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

private struct EditPost: View {
    let model: SocialModel
    let post: Post
    @Environment(\.dismiss) private var dismiss
    @State private var source = PostSource(text: "", warning: "", language: "")
    /// What the server has, to tell whether there is something to lose.
    @State private var original: PostSource?
    @State private var asking = false
    @State private var updating = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                if original != nil {
                    TextField("Post text", text: $source.text, axis: .vertical).lineLimit(3...14)
                    TextField("Content warning", text: $source.warning, axis: .vertical)
                    LanguagePicker(title: "Language", language: $source.language, unset: "Account Default")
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
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if changed { asking = true } else { dismiss() } }.disabled(updating)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .disabled(
                            !changed || updating || source.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .discardGuard(changed: changed, sending: updating, asking: $asking) { dismiss() }
        .task { if original == nil { await load() } }
    }

    private var changed: Bool {
        guard let original else { return false }
        return source.text != original.text || source.warning != original.warning
            || source.language != original.language
    }

    private func load() async {
        error = nil
        do {
            let current = try await model.client.source(post.id)
            source = current
            original = current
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

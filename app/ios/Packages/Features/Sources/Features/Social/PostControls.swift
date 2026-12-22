import Domain
import SwiftUI
import UIKit

/// The same actions on the list and in the thread, always targeting the original post. The presenter of the screen holds
/// everything that the reader would miss when the list makes the row again.
struct SocialPostControls: View {
    let model: SocialModel
    let presenter: PostPresenter
    let item: TimelineItem
    let open: (String) -> Void
    let contentVisible: Bool
    @Environment(\.posting) private var posting
    @ScaledMetric private var targetSize: CGFloat = 44
    /// How far a target reaches past its icon on both sides. The icon itself stays in line with the text of the post.
    @ScaledMetric private var targetMargin: CGFloat = 13
    @Environment(\.openSocial) private var openSocial
    @Environment(\.openURL) private var openURL

    private var work: PostWork { presenter.work(on: item.post.id) }
    private var worker: PostWorker { PostWorker(model: model, item: item, work: work) }
    private var post: Post { worker.post }
    private var updating: Bool { work.updating }
    private var writer: Posting? {
        posting.flatMap { $0.account.context == model.account.context ? $0 : nil }
    }
    private var pending: PendingSocialItem? { model.pending(.favourite(post, enabled: true)) }
    private var favourite: Bool { pending?.enabled ?? (post.actions?.favourited == true) }
    private var boosted: Bool { post.actions?.boosted == true || post.actions?.pendingBoost == true }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            if contentVisible, let room = post.voiceRoomID, let openSocial {
                Button("Open Voice Room", systemImage: "headphones") { openSocial.open(.voice(room)) }
            }
            // The post itself shows a poll that takes no vote from the reader. This one turns into its results here.
            if contentVisible, item.post.poll?.isOpen() == true, let poll = post.poll {
                PollView(poll: poll, choices: Bindable(work).choices) { choices in
                    worker.act(.vote(poll: poll.id, choices: choices))
                }
                .id(poll.id)
                .disabled(updating)
                .padding(.vertical, 4)
            }
            if contentVisible, !post.reactions.isEmpty {
                PostReactions(post: post, send: worker.act)
                    .disabled(updating || pending != nil)
            }
            HStack(alignment: .bottom, spacing: 0) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 0) { buttons }
                    ReactionLayout { buttons }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // Outside of the choice of a layout, which would take an open menu away with the one it leaves.
                menu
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
            if let error = work.error { Text(verbatim: error).foregroundStyle(.red) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.bottom, 4)
        .onChange(of: item.post) { work.forget() }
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
            .padding(.horizontal, targetMargin)
            .frame(minWidth: max(targetSize, 44), minHeight: max(targetSize, 44))
            .contentShape(Rectangle())
        }
        .disabled(!allowed)
        .accessibilityLabel(Text(name))
        .accessibilityValue(Text(verbatim: count.map { String($0) } ?? ""))
        .accessibilityAddTraits(active ? .isSelected : [])
        .padding(.leading, -targetMargin)
        // Its share of the row keeps the place of the next one. Only the button reacts to a tap.
        .frame(maxWidth: .infinity, alignment: .leading)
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
            worker.act(boosted ? .unboost : .boost)
        }
        action(
            favourite ? "Remove Favourite" : "Favourite", favourite ? "star.fill" : "star",
            count: post.counts.favourites, active: favourite
        ) {
            worker.perform { try await model.favourite(post, enabled: !favourite) }
        }.disabled(pending != nil)
        action("React", "face.smiling", active: post.actions?.reaction != nil) { ask(.react) }
            .accessibilityIdentifier("react-\(post.id)")
            .disabled(pending != nil)
    }

    private var menu: some View {
        ActionMenu(
            label: String(localized: "More Actions"), identifier: "more-\(post.id)",
            groups: PostMenu(
                post: post, author: item.author, viewerID: model.account.accountID, contentVisible: contentVisible,
                writes: writer != nil, pending: pending != nil, mutesServers: model.mutesServers
            ).groups,
            choose: choose
        )
        .frame(width: max(targetSize, 44), height: max(targetSize, 44))
        .padding(.trailing, -targetMargin)
    }

    private func choose(_ choice: PostChoice) {
        switch choice {
        case .quote: writer?.openQuote(item)
        case .bookmark(let on): worker.act(on ? .bookmark : .unbookmark)
        case .profile: openSocial?.open(.profile(item.author.id))
        case .share: break
        case .copyLink: UIPasteboard.general.url = post.url
        case .original: if let url = post.url { openURL(url) }
        case .unreact: worker.act(.unreact)
        case .reactions: ask(.details(.reactions))
        case .muteThread(let on): worker.act(on ? .muteThread : .unmuteThread)
        case .translation: ask(.details(.translation))
        case .history: ask(.details(.history))
        case .policy: ask(.details(.policy))
        case .pin(let on): worker.act(on ? .pin : .unpin)
        case .quotes: ask(.details(.quotes))
        case .quoted(let id): open(id)
        case .editArticle: worker.perform { writer?.present(try await model.client.articleSource(post)) }
        case .edit: ask(.edit)
        case .redraft: ask(.redraft)
        case .delete: ask(.delete)
        case .muteAuthor: ask(.muteAuthor)
        case .muteServer(let server): ask(.muteServer(server))
        case .blockAuthor: ask(.blockAuthor)
        case .report: ask(.report)
        }
    }

    private func ask(_ kind: PostPresenter.Request.Kind) { presenter.present(kind, for: item, open: open) }
}

/// Does what the reader chose with a post, and keeps how it went with the screen.
struct PostWorker {
    let model: SocialModel
    let item: TimelineItem
    let work: PostWork

    var post: Post { work.post(item.post) }

    func delete() {
        perform { try await model.delete(post.id) }
    }

    func redraft(using posting: Posting?) {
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

    func changeAuthor(_ action: RelationshipAction) {
        perform {
            _ = try await model.client.changeRelationship(item.author.id, action: action)
            await model.changed(.relationship)
        }
    }

    func act(_ action: PostAction) {
        perform { work.answered(try await model.apply(action, to: post), to: item.post) }
    }

    func perform(_ operation: @escaping @MainActor () async throws -> Void) {
        guard !work.updating else { return }
        work.updating = true
        work.error = nil
        Task {
            defer { work.updating = false }
            do { try await operation() } catch { work.error = socialError(error) }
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

import Domain
import SwiftUI

/// Follows the posts of an account that are on their way or were not sent, while the view is shown.
private struct OutboxFeed: ViewModifier {
    let outbox: any PostOutbox
    let context: ReaderContext
    let update: ([QueuedPost]) -> Void

    private struct Request: Hashable {
        let context: ReaderContext
        let attempt: Int
    }

    @State private var attempt = 0
    @State private var failed = false

    func body(content: Content) -> some View {
        content
            .task(id: Request(context: context, attempt: attempt)) {
                do {
                    for try await posts in outbox.observe(in: context) { update(posts) }
                } catch {
                    if !Task.isCancelled { failed = true }
                }
            }
            .alert("Could Not Update Unsent Posts", isPresented: $failed) {
                Button("Try Again") { attempt += 1 }
                Button("Cancel", role: .cancel) {}
            }
    }
}

extension View {
    func followsOutbox(
        _ outbox: any PostOutbox, in context: ReaderContext, update: @escaping ([QueuedPost]) -> Void
    ) -> some View {
        modifier(OutboxFeed(outbox: outbox, context: context, update: update))
    }
}

/// Everything of the account that the server does not have yet: each post with its progress, or why it was not sent
/// and what can be done about it.
struct OutboxScreen: View {
    let account: SignedInAccount
    let outbox: any PostOutbox
    let social: SocialModel?
    /// Opens a draft in the composer once this screen has closed.
    let open: (PostDraft) -> Void

    private struct Appeal: Identifiable {
        let id: String
        let text: String
    }

    @Environment(\.dismiss) private var dismiss
    @State private var posts: [QueuedPost]?
    @State private var discarding: QueuedPost?
    @State private var appeal: Appeal?
    @State private var failed = false

    var body: some View {
        NavigationStack {
            AlignedList {
                ForEach(posts ?? []) { post in
                    VStack(alignment: .leading, spacing: 10) {
                        OutboxPost(post: post, outbox: outbox, client: social?.client)
                        ViewThatFits(in: .horizontal) {
                            HStack { actions(of: post) }
                            VStack(alignment: .leading) { actions(of: post) }
                        }
                        .buttonStyle(.bordered)
                    }
                    .padding(.vertical, 4)
                }
            }
            .overlay {
                if posts?.isEmpty == true {
                    ContentUnavailableView("Everything Is Sent", systemImage: "checkmark.circle")
                }
            }
            .navigationTitle("Outbox")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .confirmationDialog(
                "Discard this post?", isPresented: isDiscarding, titleVisibility: .visible, presenting: discarding
            ) { post in
                Button("Discard", role: .destructive) { perform { try outbox.discard(post.id, in: account.context) } }
            } message: { _ in
                Text("Its text and media are deleted from this device.")
            }
            .alert("Could Not Complete Action", isPresented: $failed) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Check the space available on this device and try again.")
            }
            .sheet(item: $appeal) { appeal in
                if let social {
                    AppealForm(model: social, refusal: appeal.id, post: appeal.text)
                }
            }
        }
        .followsOutbox(outbox, in: account.context) { posts = $0 }
    }

    @ViewBuilder private func actions(of post: QueuedPost) -> some View {
        if post.editable {
            Button("Resume") { open(post.draft) }
        } else if post.isUnsent {
            Button("Retry") { perform { try outbox.retry(post.id, in: account.context) } }
            Button("Edit as New") { perform { open(try outbox.recover(post.id, in: account.context)) } }
            if social != nil, let decision = post.decisionID {
                Button("Appeal") { appeal = Appeal(id: decision, text: post.draft.text) }
            }
        } else {
            Button("Stop Sending") { perform { try outbox.cancel(post.id, in: account.context) } }
        }
        if post.editable || post.isUnsent {
            Button("Discard", role: .destructive) { discarding = post }
        }
    }

    private var isDiscarding: Binding<Bool> {
        Binding(get: { discarding != nil }, set: { if !$0 { discarding = nil } })
    }

    private func perform(_ action: () throws -> Void) {
        do { try action() } catch { failed = true }
    }
}

/// What a post in the outbox holds and how it stands.
private struct OutboxPost: View {
    let post: QueuedPost
    let outbox: any PostOutbox
    let client: (any DraftService)?
    @ScaledMetric private var size: CGFloat = 56

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if let media = DraftThumbnail.Source(first: post.draft) {
                DraftThumbnail(source: media, outbox: outbox, client: client)
                    .frame(width: size, height: size)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
            }
            VStack(alignment: .leading, spacing: 4) {
                OutboxStatus(post: post).font(.subheadline.weight(.medium))
                post.draft.summary.lineLimit(4)
                if let explanation = post.explanation {
                    explanation.font(.footnote).foregroundStyle(.secondary).textSelection(.enabled)
                }
                if let progress = post.progress { ProgressView(value: progress) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct OutboxStatus: View {
    let post: QueuedPost

    var body: some View {
        if post.editable {
            Label("Draft", systemImage: "doc")
        } else if post.isUnsent {
            Label("Unsent", systemImage: "exclamationmark.circle").foregroundStyle(.red)
        } else if post.draft.delivery == .save {
            Label("Saving Draft…", systemImage: "doc")
        } else if case .schedule = post.draft.delivery {
            Label("Scheduling…", systemImage: "calendar")
        } else {
            Label("Sending…", systemImage: "paperplane").foregroundStyle(.secondary)
        }
    }
}

extension QueuedPost {
    /// Why the post was not sent, or why sending it takes longer.
    var explanation: Text? {
        guard isUnsent else { return reason.map { Text(verbatim: $0) } }
        switch failure {
        case .refused: return reason.map { Text(verbatim: $0) } ?? Text("The server refused this post.")
        case .targetGone: return Text("The post or event it belongs to is gone, or you can no longer see it.")
        case .media: return Text("The server could not process an attachment.")
        case .missingFile: return Text("An attachment is missing from this device.")
        case .signIn: return Text("It waited a day for you to sign in again.")
        case .canceled: return Text("You stopped sending this post.")
        case .unconfirmed:
            return Text("The server did not confirm delivery. Check your timeline before retrying.")
        case nil:
            return reason.map { Text(verbatim: $0) }
                ?? Text("The server did not confirm delivery. Check your timeline before retrying.")
        }
    }
}

extension PostDraft {
    /// What names the draft in a list: its title, warning or text, else what it holds.
    @ViewBuilder var summary: some View {
        let title = article?.title.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !title.isEmpty {
            EmojiText(title)
        } else if !spoilerText.isEmpty {
            EmojiText(spoilerText)
        } else if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            EmojiText(text)
        } else if let poll {
            EmojiText(poll.options.filter { !$0.isEmpty }.joined(separator: " · ")) { Text("Poll: \($0)") }
        } else if attachmentCount > 0 {
            Text("\(attachmentCount) attachments")
        } else {
            Text("Empty draft").italic()
        }
    }
}

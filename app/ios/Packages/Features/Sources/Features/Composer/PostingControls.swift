import Domain
import SwiftUI

/// The tab accessory's container and its contents share the same availability.
struct TimelineComposerBar: ViewModifier {
    let context: ReaderContext?
    @Environment(\.posting) private var posting

    func body(content: Content) -> some View {
        if #available(iOS 26.1, *) {
            let writer = posting.flatMap { $0.account.context == context ? $0 : nil }
            content.tabViewBottomAccessory(isEnabled: writer != nil) {
                if let writer { TimelineComposerEntry(posting: writer) }
            }
        } else {
            content
        }
    }
}

/// The trailing part of the system tab accessory starts a post without changing tabs.
struct TimelineComposerEntry: View {
    let posting: Posting

    var body: some View {
        HStack(spacing: 12) {
            Button("Server Drafts", systemImage: "doc") { posting.browse() }
                .labelStyle(.iconOnly)
                .padding(.horizontal, 8)
            Divider().padding(.vertical, 10)
            Button {
                posting.open(nil, false)
            } label: {
                HStack {
                    Text("New Post").font(.headline)
                    Spacer(minLength: 4)
                    HandleText(address: posting.account.address)
                        .font(.caption).lineLimit(1).truncationMode(.middle)
                        .foregroundStyle(.secondary)
                    Image(systemName: "square.and.pencil").font(.title3)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .accessibilityLabel("New Post")
            .accessibilityValue(Text(verbatim: posting.account.address))
        }
        .padding(.horizontal)
        .buttonStyle(.borderless)
    }
}

struct PostingControls: ViewModifier {
    let context: ReaderContext
    var isThread = false
    var reply: TimelineItem?
    @Environment(\.posting) private var posting

    @Environment(\.openSocial) private var openSocial

    func body(content: Content) -> some View {
        if let posting, posting.account.context == context {
            content
                .toolbar {
                    if let event = reply?.post.eventID, let openSocial {
                        ToolbarItem(placement: .secondaryAction) {
                            Button("Event Board", systemImage: "calendar") { openSocial.open(.event(event)) }
                        }
                    }
                    if let reply, reply.post.actions?.allowsReply != false,
                        reply.post.unshownParts?.contains(.eventBoard) != true
                    {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button("Reply", systemImage: "arrowshape.turn.up.left") { posting.open(reply, false) }
                        }
                    }
                }
                .safeAreaInset(edge: .top, spacing: 0) {
                    // A thread shows the replies that are on their way below the posts they answer.
                    if !isThread { OutboxRows(context: context, outbox: posting.outbox).id(context) }
                }
        } else {
            content
        }
    }
}

/// One line over a list for what the server does not have yet, which opens the outbox. It stays visible over an empty
/// or offline timeline, and the server's posts keep their own scroll position.
struct OutboxRows: View {
    let context: ReaderContext
    let outbox: any PostOutbox
    var eventID: String?
    var messagesOnly = false
    @Environment(\.posting) private var posting
    var onRemoval: (() -> Void)?

    @State private var entries: [QueuedPost] = []

    private var failed: Int { entries.filter(\.isUnsent).count }
    private var sending: [QueuedPost] { entries.filter { !$0.isUnsent && !$0.editable } }

    /// The progress of everything that is being uploaded, together.
    private var progress: Double? {
        let parts = sending.compactMap(\.progress)
        return parts.isEmpty ? nil : parts.reduce(0, +) / Double(parts.count)
    }

    var body: some View {
        VStack(spacing: 0) {
            if !entries.isEmpty, let posting, posting.account.context == context {
                Button(action: posting.showOutbox) { line }
                    .buttonStyle(.plain)
                    .background(.bar)
                Divider()
            }
        }
        .followsOutbox(outbox, in: context) { posts in
            let current = posts.filter {
                $0.draft.eventID == eventID && (!messagesOnly || $0.draft.visibility == .direct)
            }
            if !Set(entries.map(\.id)).isSubset(of: current.map(\.id)) { onRemoval?() }
            entries = current
        }
    }

    private var line: some View {
        VStack(spacing: 6) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    if failed > 0 {
                        Label("\(failed) unsent posts", systemImage: "exclamationmark.circle.fill")
                            .foregroundStyle(.red)
                    }
                    if !sending.isEmpty {
                        Label("Sending \(sending.count) posts", systemImage: "paperplane")
                    } else if failed == 0 {
                        Label("\(entries.count) drafts to finish", systemImage: "doc")
                    }
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            if let progress { ProgressView(value: progress) }
        }
        .font(.subheadline.weight(.medium))
        .padding(.horizontal)
        .padding(.vertical, 8)
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("Opens the outbox.")
    }
}

/// A reply on its way, under the post of the thread that it answers.
struct PendingReply: View {
    let post: QueuedPost
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            VStack(alignment: .leading, spacing: 4) {
                OutboxStatus(post: post).font(.subheadline.weight(.medium))
                post.draft.summary.lineLimit(3)
                if let progress = post.progress { ProgressView(value: progress) }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Opens the outbox.")
    }
}

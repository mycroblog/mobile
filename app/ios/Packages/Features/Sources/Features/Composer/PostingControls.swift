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
    var threadID: String?
    var reply: TimelineItem?
    @Environment(\.posting) private var posting

    @Environment(\.openEvent) private var openEvent

    func body(content: Content) -> some View {
        if let posting, posting.account.context == context {
            content
                .toolbar {
                    if let event = reply?.post.eventID, let openEvent {
                        ToolbarItem(placement: .secondaryAction) {
                            Button("Event Board", systemImage: "calendar") { openEvent.open(event) }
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
                    OutboxRows(
                        context: context, threadID: threadID, outbox: posting.outbox, eventID: reply?.post.eventID
                    )
                    .id(context)
                }
        } else {
            content
        }
    }
}

/// Pending posts stay visible even over an empty or offline timeline. The server's posts keep their own scroll position.
struct OutboxRows: View {
    let context: ReaderContext
    let threadID: String?
    let outbox: any PostOutbox
    var eventID: String?
    var messagesOnly = false
    @Environment(\.posting) private var posting
    var onRemoval: (() -> Void)?

    @ScaledMetric(relativeTo: .body) private var maximumHeight: CGFloat = 150
    @State private var entries: [QueuedPost] = []
    @State private var failed = false
    @State private var observation = 0

    var body: some View {
        VStack(spacing: 0) {
            if !entries.isEmpty {
                ViewThatFits(in: .vertical) {
                    rows.fixedSize(horizontal: false, vertical: true)
                    ScrollView { rows }
                }
                .frame(maxHeight: maximumHeight)
                .background(.bar)
            }
        }
        .task(id: observation) {
            do {
                for try await posts in outbox.observe(in: context) {
                    let current = posts.filter {
                        $0.draft.eventID == eventID && (!messagesOnly || $0.draft.visibility == .direct)
                            && (threadID == nil || $0.draft.replyTo == threadID)
                    }
                    if !Set(entries.map(\.id)).isSubset(of: current.map(\.id)) { onRemoval?() }
                    entries = current
                }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
        .alert("Could Not Update Unsent Posts", isPresented: $failed) {
            Button("Try Again") { observation += 1 }
            Button("Cancel", role: .cancel) {}
        }
    }

    private var rows: some View {
        VStack(spacing: 0) {
            ForEach(entries) { post in
                VStack(alignment: .leading, spacing: 4) {
                    if post.editable {
                        Label("Draft", systemImage: "doc")
                    } else if post.isUnsent {
                        Label("Unsent", systemImage: "exclamationmark.circle")
                            .foregroundStyle(.red)
                    } else if post.draft.delivery == .save {
                        Label("Saving Draft…", systemImage: "doc")
                    } else if case .schedule = post.draft.delivery {
                        Label("Scheduling…", systemImage: "calendar")
                    } else {
                        Label("Sending…", systemImage: "paperplane")
                            .foregroundStyle(.secondary)
                    }
                    Text(verbatim: post.draft.spoilerText.isEmpty ? post.draft.text : post.draft.spoilerText)
                        .lineLimit(2)
                        .textSelection(.enabled)
                    if let reason = post.reason {
                        Text(verbatim: reason).font(.footnote).textSelection(.enabled)
                    } else if post.isUnsent {
                        Text("The server did not confirm delivery. Check your timeline before retrying.")
                            .font(.footnote)
                    }
                    if post.isUnsent || post.editable {
                        HStack {
                            if !post.editable {
                                Button("Retry") {
                                    do { try outbox.retry(post.id, in: context) } catch { failed = true }
                                }
                            }
                            if let posting, posting.account.context == context {
                                Button(post.editable ? "Resume" : "Edit as New") {
                                    do {
                                        let draft =
                                            post.editable ? post.draft : try outbox.recover(post.id, in: context)
                                        posting.present(draft)
                                    } catch { failed = true }
                                }
                            }
                            Button("Discard", role: .destructive) {
                                do { try outbox.discard(post.id, in: context) } catch { failed = true }
                            }
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .accessibilityElement(children: .contain)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal)
                .padding(.vertical, 8)
                Divider()
            }
        }
    }
}

import Domain
import SwiftUI

/// The scene presents the sheet. Each navigation bar supplies its own entry point.
struct PostingControls: ViewModifier {
    let context: ReaderContext
    var threadID: String?
    var reply: TimelineItem?
    @Environment(\.posting) private var posting

    func body(content: Content) -> some View {
        if let posting, posting.account.context == context {
            content
                .toolbar {
                    ToolbarItem(placement: .primaryAction) {
                        if threadID == nil {
                            Button("New Post", systemImage: "square.and.pencil") { posting.open(nil, false) }
                        } else if let reply, reply.post.actions?.allowsReply != false {
                            Button("Reply", systemImage: "arrowshape.turn.up.left") { posting.open(reply, false) }
                        }
                    }
                }
                .safeAreaInset(edge: .top, spacing: 0) {
                    OutboxRows(context: context, threadID: threadID, outbox: posting.outbox)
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
    var messagesOnly = false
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
                        (!messagesOnly || $0.draft.visibility == .direct)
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
                    if post.isUnsent {
                        Label("Unsent", systemImage: "exclamationmark.circle")
                            .foregroundStyle(.red)
                    } else {
                        Label("Sending…", systemImage: "paperplane")
                            .foregroundStyle(.secondary)
                    }
                    Text(verbatim: post.draft.spoilerText.isEmpty ? post.draft.text : post.draft.spoilerText)
                        .lineLimit(2)
                    if let reason = post.reason {
                        Text(verbatim: reason).font(.footnote)
                    } else if post.isUnsent {
                        Text("The server did not confirm delivery. Check your timeline before retrying.")
                            .font(.footnote)
                    }
                    if post.isUnsent {
                        HStack {
                            Button("Retry") {
                                do { try outbox.retry(post.id, in: context) } catch { failed = true }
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

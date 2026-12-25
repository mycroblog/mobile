import Domain
import SwiftUI

/// The screen of a post's thread (#43): the ancestors, the post, emphasized with its full time, and the descendants
/// indented by their reply depth, pulled to refresh. A post that is gone or not visible says so, with a way back.
struct ThreadScreen: View {
    @Bindable var model: ThreadModel
    @State private var revealedFilter: String?
    @Environment(\.socialModel) private var socialModel
    @Environment(\.posting) private var posting
    @Environment(\.compactPosts) private var compactPosts
    /// The replies of the reader that the server does not have yet.
    @State private var pending: [QueuedPost] = []
    /// Opens a post of the thread over it.
    let open: (String) -> Void
    /// Closes the thread.
    let back: () -> Void

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.scenePhase) private var scenePhase
    /// How far each level of replies is indented.
    @ScaledMetric(relativeTo: .body) private var indentStep: CGFloat = 16
    @ScaledMetric(relativeTo: .body) private var replyLineWidth: CGFloat = 2
    let savedPosition: () -> ReadingPosition?
    let savePosition: (ReadingPosition?) -> Void

    /// The deepest level that is indented further: three levels in compact width, where the text needs the width,
    /// six in regular width. Deeper replies stay at that indent.
    private var maxIndentedDepth: Int { horizontalSizeClass == .compact ? 3 : 6 }

    var body: some View {
        content
            .presentsPosts(as: socialModel?.account.context == model.context ? socialModel : nil)
            .modifier(
                PostingControls(
                    context: model.context, isThread: true,
                    reply: model.isGone ? nil : model.focus.flatMap { folded($0) ? nil : $0.timelineItem })
            )
            .navigationTitle("post.title")
            .navigationBarTitleDisplayMode(.inline)
            .task(id: model.attempt) { await model.run() }
            .onChange(of: scenePhase.isOnScreen) { _, onScreen in
                if onScreen { Task { await model.refresh() } }
            }
            .onDisappear { revealedFilter = nil }
            .modifier(PendingReplies(context: model.context, posts: $pending))
    }

    @ViewBuilder private var content: some View {
        if model.isGone {
            ContentUnavailableView {
                Label("Post Not Available", systemImage: "eye.slash")
            } description: {
                Text("This post was deleted, or you are not allowed to see it.")
            } actions: {
                Button("Go Back", action: back)
                    .buttonStyle(.borderedProminent)
            }
        } else if model.items.isEmpty {
            if model.storeFailed {
                FailureView(
                    message: String(localized: "Could not read the posts kept on this device. Check its free space.")
                ) { model.reopen() }
            } else if case .failed(let error, let retryAt) = model.status {
                ScrollView {
                    ContentUnavailableView {
                        Label("Could Not Load the Post", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(error.threadMessage(host: model.context.host))
                    } actions: {
                        RetryButton(retryAt: retryAt, retry: retry)
                            .buttonStyle(.borderedProminent)
                    }
                    .containerRelativeFrame(.vertical)
                }
                .refreshable { await model.refresh() }
            } else {
                ProgressView("Loading the post…")
            }
        } else {
            list
        }
    }

    private func folded(_ item: ThreadItem) -> Bool {
        guard let label = item.timelineItem.post.filterLabel else { return false }
        return revealedFilter != label
    }

    private func expanded(_ item: ThreadItem) -> Bool {
        item.timelineItem.post.filterLabel == nil ? model.openedContentWarnings.contains(item.id) : !folded(item)
    }

    /// The posts before and after the opened one follow the choice of the reader. The opened one keeps its row of
    /// actions and its counts.
    private func isCompact(_ item: ThreadItem) -> Bool { compactPosts && item.entry.role != .focus }

    private var list: some View {
        let rows = ThreadRow.rows(
            of: model.items, isOpen: expanded, isMediaShown: { model.shownMedia.contains($0.id) })
        // As the posts below get their actions: only as the account that reads this thread.
        let acts = socialModel?.account.context == model.context
        return PostList(ids: rows.map(\.id), saved: savedPosition, focus: model.postID, save: savePosition) {
            geometry, remember in
            if case .failed(let error, let retryAt) = model.status {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Could Not Load the Replies")
                        .font(.headline)
                    Text(error.threadMessage(host: model.context.host))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    RetryButton(retryAt: retryAt, retry: retry)
                        .buttonStyle(.bordered)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .contain)
                .padding()
                .background(.fill.quaternary)
            }
            ForEach(rows) { entry in
                VStack(spacing: 0) {
                    row(entry, remember: remember)
                        .padding(.horizontal)
                        .revealsPostActions(entry.id, enabled: isCompact(entry.item) && acts)
                    if entry.part.isLast {
                        Divider()
                        replies(to: entry.item)
                    }
                }
                .measuredPost(entry.id, in: geometry)
            }
            if model.status == .refreshing, model.wasLoaded == false {
                ProgressView()
                    .frame(maxWidth: .infinity)
            }
        }
        .refreshable { await model.refresh() }
    }

    @ViewBuilder private func replies(to item: ThreadItem) -> some View {
        ForEach(pending.filter { $0.draft.replyTo == item.id }) { post in
            PendingReply(post: post) { posting?.showOutbox() }
                .padding(.leading, CGFloat(min(item.entry.depth + 1, maxIndentedDepth)) * indentStep)
                .padding(.horizontal)
                .frame(maxWidth: .infinity)
            Divider()
        }
    }

    private func row(_ entry: ThreadRow, remember: @escaping (String) -> Void) -> some View {
        let item = entry.item
        let depth = min(item.entry.depth, maxIndentedDepth)
        let indent = CGFloat(depth) * indentStep
        let isFocus = item.entry.role == .focus
        return PostView(
            item: item.timelineItem,
            isContentOpen: expanded(item),
            isMediaShown: model.shownMedia.contains(item.id),
            toggleContent: {
                if let label = item.timelineItem.post.filterLabel {
                    revealedFilter = folded(item) ? label : nil
                } else {
                    model.toggleContentWarning(of: item.id)
                }
            },
            toggleMedia: { model.toggleMedia(of: item.id) },
            open: isFocus
                ? nil
                : {
                    remember(entry.id)
                    open(item.id)
                },
            isFocused: isFocus,
            openRelated: { id in
                remember(entry.id)
                open(id)
            },
            rowIdentifier: "thread-post-\(item.id)",
            part: entry.part,
            isCompact: isCompact(item)
        )
        .equatable()
        .accessibilityValue(item.entry.depth > 0 ? Text("Reply, level \(item.entry.depth)") : Text(verbatim: ""))
        .accessibilityAddTraits(isFocus && (entry.part == .whole || entry.part == .opening) ? .isHeader : [])
        .padding(.leading, indent)
        .overlay(alignment: .leading) {
            if depth > 0 {
                HStack(spacing: indentStep - 2) {
                    ForEach(0..<depth, id: \.self) { _ in
                        Rectangle()
                            .fill(.tertiary)
                            .frame(width: replyLineWidth)
                    }
                }
                .padding(.leading, indentStep / 2)
                .accessibilityHidden(true)
            }
        }
    }

    private func retry() {
        Task { await model.refresh() }
    }
}

extension TimelineLoadError {
    fileprivate func threadMessage(host: String) -> String {
        switch self {
        case .unreachable: String(localized: "Could not reach \(host). Check your connection.")
        case .notFound: String(localized: "This post was deleted, or you are not allowed to see it.")
        case .rateLimited(let seconds?):
            String(localized: "The server asked to wait \(seconds) seconds before trying again.")
        case .rateLimited(nil): String(localized: "The server asked to wait before trying again.")
        case .problem(let title, _): title
        case .invalidAnswer: String(localized: "The server answered with something that is not a post.")
        }
    }
}

/// Follows the outbox of the account that reads, and shows nothing where nobody can post.
private struct PendingReplies: ViewModifier {
    let context: ReaderContext
    @Binding var posts: [QueuedPost]
    @Environment(\.posting) private var posting

    func body(content: Content) -> some View {
        content.background {
            if let posting, posting.account.context == context {
                Color.clear.followsOutbox(posting.outbox, in: context) { queued in
                    posts = queued.filter { $0.draft.replyTo != nil }
                }
            }
        }
    }
}

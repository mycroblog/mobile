import Domain
import SwiftUI

/// The screen of a post's thread (#43): the ancestors, the post, emphasized with its full time, and the descendants
/// indented by their reply depth, pulled to refresh. A post that is gone or not visible says so, with a way back.
struct ThreadScreen: View {
    @Bindable var model: ThreadModel
    @State private var revealedFilter: String?
    @Environment(\.socialModel) private var socialModel
    /// Opens a post of the thread over it.
    let open: (String) -> Void
    /// Closes the thread.
    let back: () -> Void

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    /// How far each level of replies is indented.
    @ScaledMetric(relativeTo: .body) private var indentStep: CGFloat = 16
    @ScaledMetric(relativeTo: .body) private var replyLineWidth: CGFloat = 2
    /// The widest the posts run, so that lines stay readable in a wide window.
    @ScaledMetric(relativeTo: .body) private var readableWidth: CGFloat = 640
    let savedPosition: ReadingPosition?
    let savePosition: (ReadingPosition?) -> Void

    /// The deepest level that is indented further: three levels in compact width, where the text needs the width,
    /// six in regular width. Deeper replies stay at that indent.
    private var maxIndentedDepth: Int { horizontalSizeClass == .compact ? 3 : 6 }

    var body: some View {
        content
            .modifier(
                PostingControls(
                    context: model.context, threadID: model.postID,
                    reply: model.isGone ? nil : model.focus.flatMap { folded($0) ? nil : $0.timelineItem })
            )
            .navigationTitle("Post")
            .navigationBarTitleDisplayMode(.inline)
            .task { await model.run() }
            .onDisappear { revealedFilter = nil }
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
            if case .failed(let error, let retryAt) = model.status {
                ScrollView {
                    ContentUnavailableView {
                        Label("Could Not Load the Post", systemImage: "exclamationmark.triangle")
                    } description: {
                        Text(error.threadMessage(host: model.context.host))
                    } actions: {
                        ThreadRetryButton(retryAt: retryAt, retry: retry)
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

    private var list: some View {
        PostList(ids: model.items.map(\.id), saved: savedPosition, focus: model.postID, save: savePosition) {
            geometry, remember in
            if case .failed(let error, let retryAt) = model.status {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Could Not Load the Replies")
                        .font(.headline)
                    Text(error.threadMessage(host: model.context.host))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    ThreadRetryButton(retryAt: retryAt, retry: retry)
                        .buttonStyle(.bordered)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .contain)
                .padding()
                .background(.fill.quaternary)
            }
            ForEach(model.items) { item in
                VStack(spacing: 0) {
                    row(item, remember: remember)
                        .padding(.horizontal)
                        .frame(maxWidth: readableWidth)
                        .frame(maxWidth: .infinity)
                    if item.entry.role == .focus, !folded(item), let socialModel,
                        socialModel.account.context == model.context
                    {
                        SocialPostControls(
                            model: socialModel, item: item.timelineItem, open: open,
                            contentVisible: !item.timelineItem.isContentHidden
                                || expanded(item)
                        )
                        .padding(.horizontal)
                        .frame(maxWidth: readableWidth)
                        .frame(maxWidth: .infinity)
                    }
                    Divider()
                }
                .measuredPost(item.id, in: geometry)
            }
            if model.status == .refreshing, model.wasLoaded == false {
                ProgressView()
                    .frame(maxWidth: .infinity)
            }
        }
        .refreshable { await model.refresh() }
    }

    private func row(_ item: ThreadItem, remember: @escaping (String) -> Void) -> some View {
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
                    remember(item.id)
                    open(item.id)
                },
            isFocused: isFocus
        )
        .accessibilityIdentifier("thread-post-\(item.id)")
        .accessibilityValue(item.entry.depth > 0 ? Text("Reply, level \(item.entry.depth)") : Text(verbatim: ""))
        .accessibilityAddTraits(isFocus ? .isHeader : [])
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

/// "Try Again", disabled with the time left until the rate limit allows it.
private struct ThreadRetryButton: View {
    let retryAt: Date?
    let retry: () -> Void

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let waiting = retryAt.map { $0 > context.date } ?? false
            Button(action: retry) {
                if waiting, let retryAt {
                    Text("Try Again in \(Text(retryAt, style: .timer))")
                } else {
                    Text("Try Again")
                }
            }
            .disabled(waiting)
        }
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

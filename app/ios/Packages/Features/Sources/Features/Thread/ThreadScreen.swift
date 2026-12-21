import Domain
import SwiftUI

/// The screen of a post's thread (#43): the ancestors, the post, emphasized with its full time, and the descendants
/// indented by their reply depth, pulled to refresh. A post that is gone or not visible says so, with a way back.
struct ThreadScreen: View {
    @Bindable var model: ThreadModel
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
    @State private var visibleHeight: CGFloat = .infinity
    /// Where the rows are, read without redrawing.
    @State private var geometry = ThreadGeometry()
    /// Whether the reader scrolled the thread since it was shown.
    @State private var didScroll = false
    /// Whether the screen was shown once: shown again, as when a post pushed over it is popped, the list is where the
    /// reader left it.
    @State private var didAppear = false

    /// The deepest level that is indented further: three levels in compact width, where the text needs the width,
    /// six in regular width. Deeper replies stay at that indent.
    private var maxIndentedDepth: Int { horizontalSizeClass == .compact ? 3 : 6 }

    var body: some View {
        content
            .modifier(
                PostingControls(
                    context: model.context, threadID: model.postID,
                    reply: model.isGone ? nil : model.focus?.timelineItem)
            )
            .navigationTitle("Post")
            .navigationBarTitleDisplayMode(.inline)
            .task { await model.run() }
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

    // A List, where pull to refresh is the system's (the refreshable modifier names List). The post at the top is
    // kept in the model, so that a width change, which may build the screen again, scrolls back to it.
    private var list: some View {
        ScrollViewReader { proxy in
            List {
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
                    .listRowBackground(Rectangle().fill(.fill.quaternary))
                }
                ForEach(model.items) { item in
                    row(item)
                        .frame(maxWidth: readableWidth)
                        .frame(maxWidth: .infinity)
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .id(item.id)
                        .onGeometryChange(for: ClosedRange<CGFloat>.self) { proxy in
                            let frame = proxy.frame(in: .global)
                            return frame.minY...max(frame.minY, frame.maxY)
                        } action: { span in
                            geometry.rows[item.id] = span
                            keepTopPost()
                        }
                }
                if model.status == .refreshing, model.wasLoaded == false {
                    ProgressView()
                        .frame(maxWidth: .infinity)
                }
            }
            .listStyle(.plain)
            .onGeometryChange(for: CGFloat.self) { proxy in
                proxy.frame(in: .global).minY + proxy.safeAreaInsets.top
            } action: { top in
                geometry.listTop = top
            }
            .onScrollGeometryChange(for: CGFloat.self) { scroll in
                scroll.containerSize.height - scroll.contentInsets.top - scroll.contentInsets.bottom
            } action: { _, height in
                guard height > 0 else { return }
                visibleHeight = height
            }
            .onScrollPhaseChange { _, phase in
                if phase == .interacting { didScroll = true }
            }
            .environment(\.visibleHeight, visibleHeight)
            .refreshable { await model.refresh() }
            .onAppear {
                // The thread opens at the opened post, with its ancestors above it; built again, as after a width
                // change, at the reader's post.
                guard !didAppear else { return }
                didAppear = true
                scrollToTopPost(with: proxy)
            }
            .onChange(of: model.items.map(\.id)) {
                // The ancestors arrive above the opened post: keep it at the top until the reader scrolls.
                if !didScroll { scrollToTopPost(with: proxy) }
            }
        }
    }

    /// Scrolls to the post the reader was at, or to the opened post.
    private func scrollToTopPost(with proxy: ScrollViewProxy) {
        let target = model.topPostID ?? model.postID
        guard model.items.contains(where: { $0.id == target }) else { return }
        proxy.scrollTo(target, anchor: .top)
    }

    /// Keeps the post at the top of what the reader sees as where they are in the thread, once they scrolled.
    private func keepTopPost() {
        guard didScroll else { return }
        let line = geometry.listTop + 1
        guard let top = model.items.first(where: { geometry.rows[$0.id]?.contains(line) == true })?.id,
            top != model.topPostID
        else { return }
        model.topPostID = top
    }

    private func row(_ item: ThreadItem) -> some View {
        let depth = min(item.entry.depth, maxIndentedDepth)
        let indent = CGFloat(depth) * indentStep
        let isFocus = item.entry.role == .focus
        return PostView(
            item: item.timelineItem,
            isContentOpen: model.openedContentWarnings.contains(item.id),
            isMediaShown: model.shownMedia.contains(item.id),
            toggleContent: { model.toggleContentWarning(of: item.id) },
            toggleMedia: { model.toggleMedia(of: item.id) },
            open: isFocus ? nil : { open(item.id) },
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

/// The positions of the rows on the screen and the top of the list, kept out of observation so that scrolling redraws
/// nothing.
private final class ThreadGeometry {
    var rows: [String: ClosedRange<CGFloat>] = [:]
    var listTop: CGFloat = 0
}

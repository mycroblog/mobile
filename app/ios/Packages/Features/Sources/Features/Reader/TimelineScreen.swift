import Domain
import SwiftUI

/// The screen of a timeline: the posts the store holds, newest first, pulled to refresh, with older
/// pages read when the reader reaches the end, and the reading position kept across launches (ADR-0008 §3). A tap on a
/// post opens its thread, the boosted post's for a boost (#43).
struct TimelineScreen: View {
    let model: TimelineModel
    let title: LocalizedStringKey
    /// The ID of the post whose thread is open beside the list, which the list marks; nil in compact width, where the
    /// thread covers the list.
    var selection: String?
    /// Opens the thread of the post of the ID, or nil when posts do not open.
    var open: ((String) -> Void)?

    /// The widest the posts run, so that lines stay readable in a wide window.
    @ScaledMetric(relativeTo: .body) private var readableWidth: CGFloat = 640

    @Environment(\.displayOptions) private var display
    @Environment(\.socialModel) private var social
    @Environment(\.openSocial) private var openSocial
    @State private var presented: String?
    @State private var jump = 0

    private var matches: [TimelineItem] { model.items.filter { display.accepts($0.post.language) } }

    var body: some View {
        content
            .modifier(PostingControls(context: model.context))
            .navigationTitle(title)
            // An inline title keeps the top of the list in one place, so that the reading position and the scroll
            // to the top that a tap on the tab asks for both land below the bar.
            .navigationBarTitleDisplayMode(.inline)
            .task { await model.run() }
            .onChange(of: matches.first?.id, initial: true) { _, current in
                if presented == nil || !matches.contains(where: { $0.id == presented })
                    || (display.autoInsert && model.savedPosition == nil)
                {
                    presented = current
                }
            }
            .onChange(of: display.autoInsert) { _, auto in if auto { presented = matches.first?.id } }
            .onChange(of: model.savedPosition) { _, position in
                if position == nil && display.autoInsert { presented = matches.first?.id }
            }
    }

    @ViewBuilder private var content: some View {
        if model.items.isEmpty {
            emptyState
        } else {
            list
        }
    }

    @ViewBuilder private var emptyState: some View {
        switch model.status {
        case .failed(let error, let retryAt):
            ScrollView {
                FailureView(error: error, host: model.context.host, retryAt: retryAt, retry: retry)
                    .containerRelativeFrame(.vertical)
            }
            .refreshable { await model.refresh() }
        case .idle where model.wasLoaded:
            ScrollView {
                suggestions
                ContentUnavailableView {
                    Label("No Posts Yet", systemImage: "text.bubble")
                } description: {
                    Text("Nothing has been posted to this timeline. Pull down to check again.")
                }
                .containerRelativeFrame(.vertical)
            }
            .refreshable { await model.refresh() }
        default:
            ProgressView("Loading posts…")
        }
    }

    @ViewBuilder private var suggestions: some View {
        if model.timeline == .home, let social, social.account.followsNobody == true,
            social.account.postingDefaults?.singleUser != true
        {
            HomeSuggestions(model: social)
        }
    }

    private var list: some View {
        let items = matches
        let waiting = items.firstIndex { $0.id == presented } ?? 0
        let visible = display.autoInsert ? items[...] : items.dropFirst(waiting)
        return PostList(ids: visible.map(\.id), saved: model.savedPosition, jump: jump, save: model.save(position:)) {
            geometry, remember in
            if case .failed(let error, let retryAt) = model.status {
                FailureBanner(error: error, host: model.context.host, retryAt: retryAt, retry: retry)
            }
            suggestions
            ForEach(visible) { item in
                VStack(spacing: 0) {
                    if model.timeline == .home, item.post.filterLabel == nil, let openSocial {
                        ForEach(item.post.followedTags ?? [], id: \.self) { tag in
                            Button {
                                openSocial.open(.hashtag(tag))
                            } label: {
                                Label("#" + tag, systemImage: "number")
                            }.font(.subheadline)
                        }
                    }
                    PostView(
                        item: item,
                        // Kept by post, the boosted one for a boost, so that the thread shows the same choice.
                        isContentOpen: model.openedContentWarnings.contains(item.post.id),
                        isMediaShown: model.shownMedia.contains(item.post.id),
                        toggleContent: { model.toggleContentWarning(of: item.post.id) },
                        toggleMedia: { model.toggleMedia(of: item.post.id) },
                        open: open.map { open in
                            {
                                remember(item.id)
                                open(item.post.id)
                            }
                        },
                        openRelated: { id in
                            remember(item.id)
                            open?(id)
                        },
                        rowIdentifier: "timeline-entry-\(item.id)"
                    )
                    .environment(\.socialModel, social?.account.context == model.context ? social : nil)
                    .accessibilityAddTraits(isSelected(item) ? .isSelected : [])
                    .padding(.horizontal)
                    .frame(maxWidth: readableWidth)
                    .frame(maxWidth: .infinity)
                    .background(isSelected(item) ? AnyShapeStyle(.tint.opacity(0.18)) : AnyShapeStyle(.clear))
                    Divider()
                }
                .measuredPost(item.id, in: geometry)
            }
            if model.hasOlder {
                olderFooter
            } else {
                Text("You have reached the oldest post.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding()
            }
        }
        .safeAreaInset(edge: .top) {
            if waiting > 0 {
                Button("Show new posts (\(waiting))") {
                    presented = items.first?.id
                    model.save(position: nil)
                    jump += 1
                }
                .buttonStyle(.borderedProminent)
            }
        }
        .refreshable { await model.refresh() }
    }

    @ViewBuilder private var olderFooter: some View {
        if case .loadingOlder = model.status {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding()
        } else if case .failed = model.status {
            EmptyView()
        } else {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding()
                .onAppear { Task { await model.loadOlder() } }
        }
    }

    private func retry() {
        Task { await model.retry() }
    }

    /// Whether the thread of `item` is open beside the list.
    private func isSelected(_ item: TimelineItem) -> Bool {
        selection == item.post.id
    }

}

/// What a failure says, and its retry, which waits for the rate limit.
private struct FailureView: View {
    let error: TimelineLoadError
    /// The host of the server, which the failure names.
    let host: String
    let retryAt: Date?
    let retry: () -> Void

    var body: some View {
        ContentUnavailableView {
            Label(error.title, systemImage: "exclamationmark.triangle")
        } description: {
            Text(error.message(host: host))
        } actions: {
            RetryButton(retryAt: retryAt, retry: retry)
                .buttonStyle(.borderedProminent)
        }
    }
}

/// A failure above posts that are already shown.
private struct FailureBanner: View {
    let error: TimelineLoadError
    /// The host of the server, which the failure names.
    let host: String
    let retryAt: Date?
    let retry: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(error.title)
                .font(.headline)
            Text(error.message(host: host))
                .font(.subheadline)
                .foregroundStyle(.secondary)
            RetryButton(retryAt: retryAt, retry: retry)
                .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(.fill.quaternary)
        .accessibilityElement(children: .contain)
    }
}

/// "Try Again", disabled with the time left until the rate limit allows it.
struct RetryButton: View {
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
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .unreachable: "Could Not Load Posts"
        case .notFound: "Timeline Not Available"
        case .rateLimited: "Too Many Requests"
        case .problem, .invalidAnswer: "Could Not Load Posts"
        }
    }

    fileprivate func message(host: String) -> String {
        switch self {
        case .unreachable: String(localized: "Could not reach \(host). Check the address and your connection.")
        case .notFound: String(localized: "This server no longer offers this timeline.")
        case .rateLimited(let seconds?):
            String(localized: "The server asked to wait \(seconds) seconds before trying again.")
        case .rateLimited(nil): String(localized: "The server asked to wait before trying again.")
        case .problem(let title, _): title
        case .invalidAnswer: String(localized: "The server answered with something that is not a timeline.")
        }
    }
}

#if DEBUG
    private struct TimelinePreview: View {
        @State private var model: TimelineModel

        init(_ fixture: TimelineFixture) {
            _model = State(initialValue: fixture.model())
        }

        var body: some View {
            NavigationStack {
                TimelineScreen(model: model, title: "Local")
            }
        }
    }

    #Preview("Loading") { TimelinePreview(.loading) }
    #Preview("Empty") { TimelinePreview(.empty) }
    #Preview("Offline") { TimelinePreview(.offline) }
    #Preview("Media, warnings and long posts") { TimelinePreview(.posts) }
    #Preview("Dark") { TimelinePreview(.posts).preferredColorScheme(.dark) }
    #Preview("Large text") { TimelinePreview(.posts).dynamicTypeSize(.accessibility5) }
#endif

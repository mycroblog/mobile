import Domain
import SwiftUI

/// The screen of a timeline: the posts the store holds, newest first, pulled to refresh, with older
/// pages read when the reader reaches the end, and the reading position kept across launches (ADR-0008 §3). A tap on a
/// post opens its thread, the boosted post's for a boost (#43).
struct TimelineScreen: View {
    let model: TimelineModel
    let title: LocalizedStringKey
    /// Opens the thread of the post of the ID, or nil when posts do not open.
    var open: ((String) -> Void)?

    @Environment(\.displayOptions) private var display
    @Environment(\.socialModel) private var social
    @State private var newPosts = NewPosts()
    @State private var jump = 0
    @State private var pulled = PulledList()
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openSocial) private var openSocial
    @Environment(\.keptScreen) private var kept

    private var matches: [TimelineItem] { model.items.filter { display.accepts($0.post.language) } }

    var body: some View {
        content
            .presentsPosts(as: social?.account.context == model.context ? social : nil)
            .modifier(PostingControls(context: model.context))
            .navigationTitle(title)
            // An inline title keeps the top of the list in one place, so that the reading position and the scroll
            // to the top that a tap on the tab asks for both land below the bar.
            .navigationBarTitleDisplayMode(.inline)
            .task(id: model.attempt) { await model.run() }
            .onChange(of: scenePhase.isOnScreen) { _, onScreen in
                if onScreen { Task { await model.refreshIfStale() } }
            }
            .onChange(of: matches.first?.id, initial: true) {
                updateNewPosts {
                    $0.change(to: $1, follow: display.autoInsert && model.savedPosition == nil)
                }
            }
            .onChange(of: display.autoInsert) { _, auto in if auto { updateNewPosts { $0.reach($1) } } }
            .onChange(of: model.savedPosition) { _, position in
                if position == nil && display.autoInsert { updateNewPosts { $0.reach($1) } }
            }
    }

    @ViewBuilder private var content: some View {
        if model.items.isEmpty {
            emptyState
        } else if matches.isEmpty {
            filteredOut
        } else {
            list
        }
    }

    @ViewBuilder private var emptyState: some View {
        switch model.status {
        case _ where model.storeFailed:
            FailureView(
                message: String(localized: "Could not read the posts kept on this device. Check its free space.")
            ) { model.reopen() }
        case .failed(let error, let retryAt):
            ScrollView {
                TimelineFailure(error: error, host: model.context.host, retryAt: retryAt, retry: retry)
                    .containerRelativeFrame(.vertical)
            }
            .refreshable { await model.refresh() }
        case .idle where model.wasLoaded:
            ScrollView {
                suggestions.readableColumn()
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

    /// Posts arrived, but the reader's languages hide all of them. Older pages come only when asked for: a filter that
    /// matches nothing would otherwise read the whole timeline.
    private var filteredOut: some View {
        ScrollView {
            ContentUnavailableView {
                Label("No Posts in Your Languages", systemImage: "line.3.horizontal.decrease.circle")
            } description: {
                Text("Your timeline languages hide the posts loaded so far.")
                if case .failed(let error, _) = model.older {
                    Text(error.message(host: model.context.host))
                }
            } actions: {
                if model.hasOlder {
                    if model.older == .loading {
                        ProgressView()
                    } else {
                        RetryButton(retryAt: model.olderRetryAt, title: "Load Older Posts") {
                            Task { await model.loadOlder() }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
                if let openSocial {
                    Button("Change Languages") { openSocial.open(.accountSettings) }
                }
            }
            .containerRelativeFrame(.vertical)
        }
        .refreshable { await model.refresh() }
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
        let waiting = newPosts.waiting(in: items.map(\.id))
        let visible = display.autoInsert ? items[...] : items.dropFirst(waiting)
        return PostList(
            ids: visible.map(\.id), saved: { model.savedPosition }, jump: jump, pulled: pulled,
            onTop: { updateNewPosts { $0.reach($1) } },
            save: { position in
                // A list that rests a little below its top is on the newest post all the same.
                if let position, position.anchorID == matches.first?.id { updateNewPosts { $0.reach($1) } }
                model.save(position: position)
                // The timeline keeps the place of the last window alone.
                kept.keep(position, in: model.timeline.rawValue)
            }
        ) {
            geometry, remember in
            if case .failed(let error, let retryAt) = model.status {
                FailureBanner(error: error, host: model.context.host, retryAt: retryAt, retry: retry)
            }
            suggestions
            ForEach(visible) { item in
                FeedPostRow(
                    item: item, showFollowedTags: model.timeline == .home,
                    contentOpen: model.openedContentWarnings.contains(item.post.id),
                    mediaShown: model.shownMedia.contains(item.post.id),
                    toggleContent: { model.toggleContentWarning(of: item.post.id) },
                    toggleMedia: { model.toggleMedia(of: item.post.id) },
                    remember: remember, open: open
                )
                .equatable()
                .measuredPost(item.id, in: geometry)
            }
            if model.hasOlder {
                OlderPages(
                    hasOlder: true, loading: model.older == .loading,
                    failure: model.olderFailure.map { $0.message(host: model.context.host) },
                    retryAt: model.olderRetryAt, page: model.olderPages, load: model.loadOlder)
            } else {
                Text(
                    model.isCutShort
                        ? LocalizedStringKey("Older posts are not kept on this device.")
                        : "You have reached the oldest post."
                )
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
                    jump += 1
                }
                .buttonStyle(.borderedProminent)
            }
        }
        .refreshable {
            let first = visible.first?.id
            let read = await model.pull()
            let newest = read.first { display.accepts($0.post.language) }?.id
            updateNewPosts { posts, _ in posts.pulled(from: first, to: newest) }
        }
    }

    /// Changes what is new above the reader, for the IDs of the list, and ends a pull whose posts are in it by now. It
    /// writes only a change, and that once: a write makes the screen again.
    private func updateNewPosts(_ change: (inout NewPosts, [String]) -> Void) {
        let ids = matches.map(\.id)
        var next = newPosts
        change(&next, ids)
        let first = next.settle(in: ids)
        if next != newPosts { newPosts = next }
        if let first { pulled = PulledList(count: pulled.count + 1, first: first) }
    }

    private func retry() {
        Task { await model.retry() }
    }

}

/// What a failure says, and its retry, which waits for the rate limit.
private struct TimelineFailure: View {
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

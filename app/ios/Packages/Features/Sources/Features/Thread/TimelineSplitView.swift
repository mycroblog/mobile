import Domain
import SwiftUI

/// A timeline and the thread of the post opened from it (#43): a list and a detail in regular width, and in compact
/// width one stack where the thread is pushed over the timeline (ADR-0009 §2). The open posts belong to the scene,
/// which keeps them above the split view and restores them (ADR-0009 §3), so a width change and the end of the process
/// keep them.
struct TimelineSplitView: View {
    let destination: TopLevelDestination
    let model: TimelineModel
    let session: ReaderSession
    @Binding var navigation: PostNavigation

    @Environment(\.scenePhase) private var scenePhase
    /// The width of the split view, which is compact when it shows one column.
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    /// The width as it is now, which a task reads after a moment.
    @State private var width = Width()

    var body: some View {
        NavigationSplitView(preferredCompactColumn: compactColumn) {
            timeline
        } detail: {
            detail
        }
        .task(id: scenePhase == .active ? ObjectIdentifier(model) : nil) {
            if scenePhase == .active { await model.followWhileVisible() }
        }
        .onChange(of: horizontalSizeClass, initial: true) { _, sizeClass in
            width.isCompact = sizeClass == .compact
            // A post open beside the list goes over it when the window narrows.
            if sizeClass != .compact, navigation.selection != nil { navigation.isPostOnTop = true }
        }
    }

    private var timeline: some View {
        TimelineScreen(
            model: model, title: destination.title,
            selection: horizontalSizeClass == .compact ? nil : navigation.selection,
            open: { navigation.open($0) })
    }

    // One stack for as long as the split view lives: when closing a post replaced the stack while collapsed, the
    // thread opened next never loaded.
    private var detail: some View {
        NavigationStack(path: $navigation.path) {
            Group {
                if let selection = navigation.selection {
                    thread(of: selection)
                } else {
                    ContentUnavailableView {
                        Label("No Post Open", systemImage: "text.bubble")
                    } description: {
                        Text("Choose a post to read it and its replies.")
                    }
                }
            }
            .navigationDestination(for: OpenedPost.self) { opened in
                thread(of: opened.id)
            }
        }
    }

    @ViewBuilder private func thread(of postID: String) -> some View {
        if let threadModel = session.threadModel(of: postID, in: model.context) {
            ThreadScreen(model: threadModel, open: { navigation.push($0) }, back: { navigation.back() })
                .id(postID)
        }
    }

    /// The column on top in compact width: the thread while a post is open over the list.
    private var compactColumn: Binding<NavigationSplitViewColumn> {
        Binding {
            navigation.isPostOnTop ? .detail : .sidebar
        } set: { column in
            // Going back from a post opened from the thread also says the list is on top, before the stack drops that
            // post: the post it was opened from is still open over the list.
            if column == .sidebar, !navigation.path.isEmpty { return }
            navigation.isPostOnTop = column == .detail && navigation.selection != nil
            guard column == .sidebar, navigation.selection != nil else { return }
            // The split view also says the list is on top when the window widens. Going back in compact width
            // closes the post, so that a wider window does not show it again; a widening keeps it.
            let width = width
            let navigation = $navigation
            Task {
                try? await Task.sleep(for: .milliseconds(600))
                if width.isCompact, !navigation.wrappedValue.isPostOnTop { navigation.wrappedValue.close() }
            }
        }
    }
}

/// Whether the split view is compact, read by a task after the moment it was asked in.
private final class Width {
    var isCompact = true
}

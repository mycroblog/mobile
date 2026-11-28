import AppData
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

    var body: some View {
        NavigationSplitView(preferredCompactColumn: compactColumn) {
            TimelineScreen(
                model: model, title: destination.title, selection: navigation.selection,
                open: { navigation.open($0) })
        } detail: {
            if let selection = navigation.selection {
                NavigationStack(path: $navigation.path) {
                    thread(of: selection)
                        .navigationDestination(for: OpenedPost.self) { opened in
                            thread(of: opened.id)
                        }
                }
            } else {
                ContentUnavailableView {
                    Label("No Post Open", systemImage: "text.bubble")
                } description: {
                    Text("Choose a post to read it and its replies.")
                }
            }
        }
    }

    @ViewBuilder private func thread(of postID: String) -> some View {
        if let threadModel = session.threadModel(of: postID) {
            ThreadScreen(model: threadModel, open: { navigation.push($0) }, back: { navigation.back() })
                .id(postID)
        }
    }

    /// The column on top in compact width: the thread while a post is open over the list. Going back to the list
    /// keeps the post open in the detail column for a wider window.
    private var compactColumn: Binding<NavigationSplitViewColumn> {
        Binding {
            navigation.isPostOnTop ? .detail : .sidebar
        } set: { column in
            navigation.isPostOnTop = column == .detail && navigation.selection != nil
        }
    }
}

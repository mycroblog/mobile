import Domain
import SwiftUI

/// A timeline or notifications and the detail opened from it. The scene owns the selected row ID and
/// any further posts opened over that detail (ADR-0009 §§2–3).
struct ReaderSplitView: View {
    enum Source {
        case timeline(TopLevelDestination, TimelineModel)
        case notifications(NotificationsModel)

        /// The name of the list for the places in the threads opened from it.
        var list: String {
            switch self {
            case .timeline(_, let model): ThreadPositions.list(model.timeline, in: model.context)
            case .notifications(let model): ThreadPositions.list(nil, in: model.context)
            }
        }

        var context: ReaderContext {
            switch self {
            case .timeline(_, let model): model.context
            case .notifications(let model): model.context
            }
        }
    }

    let source: Source
    let session: ReaderSession
    @Binding var navigation: PostNavigation
    var returnToMenu: (() -> Void)?
    let switchAccounts: () -> Void

    /// The width of the split view, which is compact when it shows one column.
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    /// The width as it is now, which a task reads after a moment.
    @State private var width = Width()

    var body: some View {
        NavigationSplitView(preferredCompactColumn: compactColumn) {
            ReaderListScreen(
                source: source, session: session, navigation: $navigation,
                selection: horizontalSizeClass == .compact ? nil : navigation.selection,
                isCovered: horizontalSizeClass == .compact && navigation.isPostOnTop, returnToMenu: returnToMenu,
                switchAccounts: switchAccounts
            )
            .opensScreens(opener { navigation.openPage($0) })
        } detail: {
            detail
                .opensScreens(opener { navigation.push($0) })
        }
        .opensScreens(as: \.openNotificationRequests) { navigation.openPage($0) }
        .onChange(of: horizontalSizeClass, initial: true) { _, sizeClass in
            width.isCompact = sizeClass == .compact
            // A post open beside the list goes over it when the window narrows.
            if sizeClass != .compact, navigation.hasDetail { navigation.isPostOnTop = true }
        }
    }

    /// Opens a screen of the account the window reads with, or nothing without one.
    private func opener(_ open: @escaping (SocialRoute) -> Void) -> ((SocialRoute) -> Void)? {
        session.social(in: source.context) == nil ? nil : open
    }

    /// The screens over the detail. A write that belongs to a detail closed meanwhile is dropped.
    private var detailPath: Binding<[SocialRoute]> {
        let page = navigation.page?.root
        let selection = navigation.selection
        return Binding {
            navigation.detailPath
        } set: { path in
            if navigation.page?.root == page, navigation.selection == selection { navigation.detailPath = path }
        }
    }

    // One stack for whatever is open: a post, a notification or any other screen. Putting another stack in its place
    // keeps the next screen from loading.
    private var detail: some View {
        NavigationStack(path: detailPath) {
            Group {
                if let page = navigation.page?.root, session.social(in: source.context) != nil {
                    item(page).id(page)
                } else if case .notifications = source {
                    if let selection = navigation.selection {
                        item(.notification(selection))
                    } else {
                        ContentUnavailableView("Choose a Notification", systemImage: "bell")
                    }
                } else if let selection = navigation.selection {
                    item(.thread(selection))
                } else {
                    ContentUnavailableView {
                        Label("No Post Open", systemImage: "text.bubble")
                    } description: {
                        Text("Choose a post to read it and its replies.")
                    }
                }
            }
            .navigationDestination(for: SocialRoute.self) { item($0) }
        }
    }

    private func item(_ route: SocialRoute) -> some View {
        ReaderDetailScreen(route: route, source: source, session: session, navigation: $navigation)
    }

    /// The column on top in compact width: the thread while a post is open over the list.
    private var compactColumn: Binding<NavigationSplitViewColumn> {
        Binding {
            navigation.isPostOnTop ? .detail : .sidebar
        } set: { column in
            // Going back from a post opened from the thread also says the list is on top, before the stack drops that
            // post: the post it was opened from is still open over the list.
            if column == .sidebar, navigation.hasPushedDetail { return }
            navigation.isPostOnTop = column == .detail && navigation.hasDetail
            guard column == .sidebar, navigation.hasDetail else { return }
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

/// The timeline or the notifications of a destination, with their bar, in a split view or in a stack.
struct ReaderListScreen: View {
    let source: ReaderSplitView.Source
    let session: ReaderSession
    @Binding var navigation: PostNavigation
    /// The row to mark as open beside the list.
    var selection: String?
    /// Whether a screen opened from the list is over it.
    let isCovered: Bool
    /// Closes the split view, which a stack does with its own back button.
    var returnToMenu: (() -> Void)?
    let switchAccounts: () -> Void

    @Environment(\.posting) private var posting
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        list
            .toolbar {
                if #unavailable(iOS 26.1), let posting, posting.account.context == source.context {
                    ToolbarItem(placement: .bottomBar) {
                        TimelineComposerEntry(posting: posting)
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    ServerInformationButton(session: session, context: source.context)
                }
                if let returnToMenu {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("More", systemImage: "chevron.backward", action: returnToMenu)
                            .accessibilityIdentifier("BackButton")
                    }
                }
                ToolbarItem(placement: .topBarLeading) {
                    AccountSwitcherButton(
                        account: session.account(of: source.context), context: source.context, open: switchAccounts)
                }
            }
            .task(id: scenePhase.isOnScreen ? publicTimeline.map(ObjectIdentifier.init) : nil) {
                if scenePhase.isOnScreen { await publicTimeline?.followWhileVisible() }
            }
    }

    // The scene keeps the user stream alive for the badge. Public streams follow the visible timeline.
    private var publicTimeline: TimelineModel? {
        guard case .timeline(_, let model) = source, model.timeline != .home else { return nil }
        return model
    }

    @ViewBuilder private var list: some View {
        switch source {
        case .timeline(let destination, let model):
            TimelineScreen(
                model: model, title: destination.title, selection: selection,
                open: { navigation.open($0) }
            )
            .keepsScreen(.tab(destination), in: model.context)
        case .notifications(let model):
            NotificationsScreen(
                model: model, selection: selection, isCovered: isCovered, requestPush: session.requestPush,
                open: { id in
                    if let account = model.item(id)?.profileID {
                        navigation.openPage(.profile(account))
                    } else if let event = model.item(id)?.eventID {
                        navigation.openPage(.event(event))
                    } else {
                        navigation.open(id)
                    }
                }
            )
            .keepsScreen(.tab(.notifications), in: model.context)
        }
    }
}

/// A screen opened from a timeline or the notifications: a thread, a notification or any other route.
struct ReaderDetailScreen: View {
    let route: SocialRoute
    let source: ReaderSplitView.Source
    let session: ReaderSession
    @Binding var navigation: PostNavigation
    @Environment(\.threadPositions) private var positions

    var body: some View {
        switch route {
        case .thread(let id):
            thread(of: id)
        case .notification(let id):
            if case .notifications(let model) = source { notification(id, of: model) }
        default:
            if let social = session.social(in: source.context) {
                SocialDetail(route: route, model: social, session: session)
            }
        }
    }

    @ViewBuilder private func notification(_ selection: String, of model: NotificationsModel) -> some View {
        if let item = model.item(selection) {
            if let id = item.eventID, session.social(in: model.context) != nil {
                // An alert selects the notification itself; the event brings its own stack.
                ProgressView().task { navigation.openPage(.event(id)) }
            } else if let id = item.voiceRoomID, let account = session.account(of: model.context) {
                VoiceRoomScreen(session: session, account: account, id: id)
            } else if let section = item.accountSection, let account = session.account(of: model.context),
                let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
            {
                AccountSectionScreen(section: section, tools: tools, origin: account.origin).id(selection)
            } else if let social = session.social(in: model.context),
                item.status?.post.filterLabel == nil,
                (item.status == nil && item.account == nil) || item.community != nil || item.isAccountNotice
            {
                NotificationNotice(item: item, social: social, openPost: { navigation.push($0) }).id(selection)
            } else if let post = item.status?.post {
                thread(of: post.id)
            } else if let account = item.profileID, session.social(in: model.context) != nil {
                // An alert selects the notification itself; the profile brings its own stack.
                ProgressView().task { navigation.openPage(.profile(account)) }
            } else {
                NotificationSummary(item: item)
                    .padding()
                    .navigationTitle("Notification")
            }
        } else if !model.hasReadStore {
            ProgressView()
        } else {
            ContentUnavailableView("Notification Not Available", systemImage: "bell.slash")
        }
    }

    @ViewBuilder private func thread(of postID: String) -> some View {
        if let threadModel = session.threadModel(of: postID, in: source.context) {
            ThreadScreen(
                model: threadModel, open: { navigation.push($0) }, back: { navigation.back() },
                savedPosition: { positions?[source.list, postID] },
                savePosition: { positions?[source.list, postID] = $0 }
            )
            .id(postID)
        }
    }
}

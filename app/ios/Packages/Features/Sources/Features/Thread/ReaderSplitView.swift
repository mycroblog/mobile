import Domain
import SwiftUI

/// A timeline or notifications and the detail opened from it. The scene owns the selected row ID and
/// any further posts opened over that detail (ADR-0009 §§2–3).
struct ReaderSplitView: View {
    enum Source {
        case timeline(TopLevelDestination, TimelineModel)
        case notifications(NotificationsModel)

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

    @Environment(\.posting) private var posting
    @Environment(\.scenePhase) private var scenePhase
    /// The width of the split view, which is compact when it shows one column.
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    /// The width as it is now, which a task reads after a moment.
    @State private var width = Width()

    var body: some View {
        NavigationSplitView(preferredCompactColumn: compactColumn) {
            sidebar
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
        } detail: {
            if case .notifications(let model) = source, let page = navigation.community?.root,
                let social = session.social(in: model.context)
            {
                communityDetail(page, social: social)
            } else {
                detail
            }
        }
        .environment(\.openNotificationRequests, OpenNotificationRequests { navigation.openCommunity($0) })
        .task(id: scenePhase == .active ? publicTimeline.map(ObjectIdentifier.init) : nil) {
            if scenePhase == .active { await publicTimeline?.followWhileVisible() }
        }
        .onChange(of: horizontalSizeClass, initial: true) { _, sizeClass in
            width.isCompact = sizeClass == .compact
            // A post open beside the list goes over it when the window narrows.
            if sizeClass != .compact, navigation.hasDetail { navigation.isPostOnTop = true }
        }
    }

    // The scene keeps the user stream alive for the badge. Public streams follow the visible timeline.
    private var publicTimeline: TimelineModel? {
        guard case .timeline(_, let model) = source, model.timeline != .home else { return nil }
        return model
    }

    @ViewBuilder private var sidebar: some View {
        let selection = horizontalSizeClass == .compact ? nil : navigation.selection
        switch source {
        case .timeline(let destination, let model):
            TimelineScreen(
                model: model, title: destination.title, selection: selection,
                open: { navigation.open($0) })
        case .notifications(let model):
            NotificationsScreen(
                model: model, selection: selection, requestPush: session.requestPush,
                open: { id in
                    if let account = model.item(id)?.profileID {
                        navigation.openCommunity(.profile(account))
                    } else if let event = model.item(id)?.eventID {
                        navigation.openCommunity(.event(event))
                    } else {
                        navigation.open(id)
                    }
                }
            )
        }
    }

    private func communityDetail(_ page: CommunityRoute, social: SocialModel) -> some View {
        let path = Binding<[SocialRoute]>(
            get: { navigation.communityPath },
            set: { if navigation.community?.root == page { navigation.communityPath = $0 } })
        return NavigationStack(path: path) {
            Group {
                if case .event(let id) = page {
                    EventDetailScreen(session: session, account: social.account, id: id)
                } else {
                    CommunityScreen(model: social, page: page)
                }
            }
            .navigationDestination(for: SocialRoute.self) { route in
                SocialDetail(route: route, model: social, session: session)
            }
        }
        .environment(\.openSocial, OpenSocial { path.wrappedValue.append($0) })
        .environment(\.openAuthor, OpenAuthor { path.wrappedValue.append(.profile($0)) })
        .environment(\.openEvent, OpenEvent { path.wrappedValue.append(.event($0)) })
        .environment(\.openVoiceRoom, OpenVoiceRoom { path.wrappedValue.append(.voice($0)) })
        .id(page)
    }

    // Preserve the post stack while the reader switches between rows. Replacing it on every compact pop
    // prevents the next thread from loading.
    private var detail: some View {
        NavigationStack(path: $navigation.path) {
            Group {
                if case .notifications(let model) = source {
                    notificationDetail(model)
                } else if let selection = navigation.selection {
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

    @ViewBuilder private func notificationDetail(_ model: NotificationsModel) -> some View {
        if let selection = navigation.selection {
            if let item = model.item(selection) {
                if let id = item.eventID, session.social(in: model.context) != nil {
                    // An alert selects the notification itself; the event brings its own stack.
                    ProgressView().task { navigation.openCommunity(.event(id)) }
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
                    ProgressView().task { navigation.openCommunity(.profile(account)) }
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
        } else {
            ContentUnavailableView("Choose a Notification", systemImage: "bell")
        }
    }

    @ViewBuilder private func thread(of postID: String) -> some View {
        if let threadModel = session.threadModel(of: postID, in: source.context) {
            ThreadScreen(
                model: threadModel, open: { navigation.push($0) }, back: { navigation.back() },
                savedPosition: navigation.positions[postID],
                savePosition: { navigation.positions[postID] = $0 }
            )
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

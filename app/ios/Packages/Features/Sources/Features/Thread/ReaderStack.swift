import Domain
import SwiftUI

/// What a stack of posts starts from: a timeline or the notifications.
enum ReaderSource {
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

    var model: ObjectIdentifier {
        switch self {
        case .timeline(_, let model): ObjectIdentifier(model)
        case .notifications(let model): ObjectIdentifier(model)
        }
    }
}

/// A timeline or the notifications with what was opened from it over it, in one column at every width (ADR-0009 §2).
/// The scene owns what is open (ADR-0009 §3).
struct ReaderStack: View {
    let source: ReaderSource
    let session: ReaderSession
    @Binding var navigation: PostNavigation
    @Binding var path: [SocialRoute]
    let switchAccounts: () -> Void

    var body: some View {
        NavigationStack(path: $path) {
            ReaderListScreen(
                source: source, session: session, navigation: $navigation, isCovered: navigation.isOpen,
                switchAccounts: switchAccounts
            )
            .navigationDestination(for: SocialRoute.self) { route in
                ReaderDetailScreen(route: route, source: source, session: session, navigation: $navigation)
            }
        }
        .opensScreens(as: \.openNotificationRequests) { navigation.openPage($0) }
    }
}

/// The timeline or the notifications of a destination, with their bar.
struct ReaderListScreen: View {
    let source: ReaderSource
    let session: ReaderSession
    @Binding var navigation: PostNavigation
    /// Whether a screen opened from the list is over it.
    let isCovered: Bool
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
                model: model, title: destination.title,
                open: { navigation.open($0) }
            )
            .keepsScreen(.tab(destination), in: model.context)
        case .notifications(let model):
            NotificationsScreen(
                model: model, isCovered: isCovered, requestPush: session.requestPush,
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
    let source: ReaderSource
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

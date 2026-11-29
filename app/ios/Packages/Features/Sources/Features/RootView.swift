import AppData
import AuthenticationServices
import Domain
import Foundation
import SwiftUI

/// The root of a scene: the top-level destinations in the OS tab container, which shows a tab bar in compact width
/// and a sidebar in regular width (ADR-0009 §2).
///
/// In regular width every destination is a tab of the sidebar. In compact width the first four are tabs and the rest
/// open from a list in a fifth tab, so that the system's More tab never appears: a NavigationStack inside it shows a
/// second navigation bar under the system's own.
public struct RootView: View {
    @SceneStorage("RootView.navigation") private var navigation = RootNavigation()
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    // The server screen belongs to the scene, above the tab container, so that rebuilding the destinations when the
    // width changes does not close it; whether it is open and the address typed in it are restored with the scene
    // (ADR-0009 §3). A result is not restored: it is looked up again with "Look up".
    @State private var serverLookup: ServerLookupModel?
    @SceneStorage("RootView.isLookingUpAServer") private var isLookingUpAServer = false
    @SceneStorage("RootView.serverAddress") private var serverAddress = ""
    /// When the set of tabs last changed: at the scene's start and when the width changes. Rebuilding the tabs makes the
    /// tab container select its first tab, which is not the reader's choice.
    @State private var tabsChangedAt = Date.now
    // The media viewer belongs to the scene too, for the same reason.
    @State private var mediaViewer: MediaViewerRequest?
    // The posts open from each timeline, for each account and the server read without one (ADR-0007 §3).
    @SceneStorage("RootView.localTimelineNavigations") private var localTimelineNavigations = ContextNavigations()
    @SceneStorage("RootView.federatedTimelineNavigations") private var federatedTimelineNavigations =
        ContextNavigations()
    // The account the window shows, by its ID, or ReaderSession.readerSelection for the server read without one; the
    // shown account is screen state only (ADR-0007 §3).
    @SceneStorage("RootView.shownAccount") private var shownAccount = ""
    @Environment(\.webAuthenticationSession) private var webAuthenticationSession
    /// The host being signed in to, while a sign-in runs.
    @State private var signingIn: String?
    @State private var signInFailure: SignInFailure?
    /// The account whose sign-out waits for the user's confirmation.
    @State private var accountToSignOut: SignedInAccount?

    private let session: ReaderSession

    /// The root of a scene, which reads the server of `session` and looks up servers with its lookup.
    public init(session: ReaderSession) {
        self.session = session
    }

    private var instanceLookup: any InstanceLookup { session.instanceLookup }

    private var isCompact: Bool { horizontalSizeClass == .compact }

    /// The context the window shows: its account, or the server read without one.
    private var shownContext: ReaderContext? { session.shownContext(saved: shownAccount) }

    /// The destinations shown: all but the server-provided timelines the shown server does not offer (ADR-0002 §6).
    private var availableDestinations: [TopLevelDestination] {
        let offered = session.publicTimelines(in: shownContext)
        return TopLevelDestination.allCases.filter { destination in
            destination.publicTimeline.map { offered.contains($0) } ?? true
        }
    }

    private func timelineModel(of destination: TopLevelDestination) -> TimelineModel? {
        guard let timeline = destination.publicTimeline, let context = shownContext,
            session.publicTimelines(in: context).contains(timeline)
        else { return nil }
        return session.model(of: timeline, in: context)
    }

    private var actions: RootActions {
        RootActions(
            chooseServer: lookUpAServer,
            open: show,
            show: { shownAccount = $0 },
            signIn: { origin in Task { await signIn(to: origin) } },
            signOut: { accountToSignOut = $0 }
        )
    }

    private var tabDestinations: [TopLevelDestination] {
        let available = availableDestinations
        return isCompact ? RootSelection.compactTabBarDestinations.filter { available.contains($0) } : available
    }

    private var tabs: some View {
        TabView(selection: tabSelection) {
            ForEach(tabDestinations, id: \.self) { destination in
                Tab(value: RootSelection.destination(destination)) {
                    if let timeline = destination.publicTimeline, let model = timelineModel(of: destination) {
                        TimelineSplitView(
                            destination: destination, model: model, session: session,
                            navigation: postNavigation(of: timeline, in: model.context)
                        )
                        .id(model.context)
                    } else {
                        NavigationStack {
                            DestinationScreen(
                                destination: destination, session: session, context: shownContext,
                                signingIn: signingIn, actions: actions)
                        }
                        .id(shownContext)
                    }
                } label: {
                    TabLabel(title: destination.title, systemImage: destination.systemImage)
                }
            }
            if isCompact {
                Tab(value: RootSelection.overflowList) {
                    NavigationStack(path: overflowPath) {
                        OverflowList()
                            .navigationDestination(for: TopLevelDestination.self) { destination in
                                DestinationScreen(
                                    destination: destination, session: session, context: shownContext,
                                    signingIn: signingIn, actions: actions)
                            }
                    }
                } label: {
                    TabLabel(title: "More", systemImage: "ellipsis")
                }
            }
        }
        .tabViewStyle(.sidebarAdaptable)
        .sidebarOnTheInnerDisplay()
        .environment(
            \.openMedia,
            OpenMediaAction { item, index in
                mediaViewer = MediaViewerRequest(item: item, index: index)
            }
        )
        .opensLinksInAppBrowser()
        .fullScreenCover(item: $mediaViewer) { request in
            MediaViewer(media: request.media, index: mediaIndex, close: { mediaViewer = nil })
                .opensLinksInAppBrowser()
        }
        .sheet(item: $serverLookup) { model in
            NavigationStack {
                ServerLookupScreen(
                    model: model,
                    choose: { address, instance in
                        session.choose(address, instance: instance)
                        shownAccount = ReaderSession.readerSelection
                        serverLookup = nil
                    },
                    signIn: { address in Task { await signIn(to: address.origin) } },
                    signingIn: signingIn
                )
            }
        }
    }

    public var body: some View {
        accountPrompts(tabs)
            .task { await session.refreshInstance() }
            .onChange(of: serverLookup?.address) { _, address in
                serverAddress = address ?? ""
            }
            .onChange(of: serverLookup == nil) { _, isClosed in
                isLookingUpAServer = !isClosed
            }
            .onAppear(perform: restoreServerLookup)
            .onAppear(perform: dropRemovedContexts)
            .onChange(of: remainingContexts) { dropRemovedContexts() }
            .onChange(of: tabDestinations) { tabsChangedAt = .now }
    }

    /// The alerts and the dialog of signing in and out, and the redirect of a sign-in that arrives as a link.
    private func accountPrompts(_ content: some View) -> some View {
        content
            .alert(
                "Could Not Sign In", isPresented: isShowingSignInFailure, presenting: signInFailure,
                actions: { _ in Button("OK", role: .cancel) {} },
                message: { failure in Text(failure.message) }
            )
            .alert(
                "Sign In Again", isPresented: isAskingToSignInAgain, presenting: session.accountsToSignInAgain.first,
                actions: { account in
                    Button("Sign In") {
                        shownAccount = account.id
                        Task { await signIn(to: account.origin) }
                    }
                    Button("Not Now", role: .cancel) { session.postponeSignIn(of: account) }
                },
                message: { account in
                    Text(
                        "\(account.address) was signed out by its server, and its notifications stopped. Sign in again to use it."
                    )
                }
            )
            .confirmationDialog(
                "Sign out of \(accountToSignOut?.address ?? "")?", isPresented: isConfirmingSignOut,
                titleVisibility: .visible, presenting: accountToSignOut,
                actions: { account in
                    Button("Sign Out", role: .destructive) {
                        Task { await session.signOut(account) }
                    }
                },
                message: { _ in Text("The app forgets this account and everything it kept of it.") }
            )
            .onOpenURL(perform: receiveCallback)
            .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                if let url = activity.webpageURL { receiveCallback(url) }
            }
    }

    /// Shows the top-level destination `destination`.
    private func show(_ destination: TopLevelDestination) {
        navigation.select(tab: .destination(destination))
    }

    /// Signs in to the server at `origin` in the browser: the server's page, in a session that keeps no cookie, so that
    /// another account of the same server can be added. The window then shows the account.
    private func signIn(to origin: URL) async {
        guard signingIn == nil else { return }
        signingIn = origin.host() ?? origin.absoluteString
        defer { signingIn = nil }
        do {
            let request = try await session.beginSignIn(to: origin)
            let callback = try await webAuthenticationSession.authenticate(
                using: request.url,
                callback: .https(host: request.callbackHost, path: request.callbackPath),
                preferredBrowserSession: .ephemeral,
                additionalHeaderFields: [:]
            )
            let account = try await session.finishSignIn(callback: callback)
            shownAccount = account.id
            serverLookup = nil
        } catch let error as SignInError {
            signInFailure = SignInFailure(error: error)
        } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
            return
        } catch is CancellationError {
            return
        } catch {
            signInFailure = SignInFailure(error: .refused(description: error.localizedDescription))
        }
    }

    /// The redirect of a sign-in that arrives as a link: the system ended the browser's session meanwhile, or the
    /// app, and the sign-in waited for it.
    private func receiveCallback(_ url: URL) {
        guard session.isSignInCallback(url) else { return }
        Task {
            do {
                let account = try await session.finishSignIn(callback: url)
                shownAccount = account.id
                serverLookup = nil
            } catch SignInError.mismatchedCallback {
                // The browser's session took it already, or it is an old link.
            } catch let error as SignInError {
                signInFailure = SignInFailure(error: error)
            } catch {
                signInFailure = SignInFailure(error: .refused(description: nil))
            }
        }
    }

    private var isShowingSignInFailure: Binding<Bool> {
        Binding {
            signInFailure != nil
        } set: {
            if !$0 { signInFailure = nil }
        }
    }

    private var isAskingToSignInAgain: Binding<Bool> {
        Binding {
            signingIn == nil && accountToSignOut == nil && !session.accountsToSignInAgain.isEmpty
        } set: { isPresented in
            // Asked once per launch; Settings signs the account in again later.
            if !isPresented, let account = session.accountsToSignInAgain.first { session.postponeSignIn(of: account) }
        }
    }

    private var isConfirmingSignOut: Binding<Bool> {
        Binding {
            accountToSignOut != nil
        } set: {
            if !$0 { accountToSignOut = nil }
        }
    }

    private func lookUpAServer() {
        serverLookup = ServerLookupModel(lookup: instanceLookup)
    }

    /// Opens the server screen again, with the address that was typed, when the scene had it open.
    private func restoreServerLookup() {
        guard isLookingUpAServer, serverLookup == nil else { return }
        serverLookup = ServerLookupModel(lookup: instanceLookup, address: serverAddress)
    }

    /// The posts open from `timeline` of `context`, which keeps them while the window shows another context.
    private func postNavigation(of timeline: PublicTimeline, in context: ReaderContext) -> Binding<PostNavigation> {
        let saved =
            switch timeline {
            case .local: $localTimelineNavigations
            case .federated: $federatedTimelineNavigations
            }
        return Binding {
            saved.wrappedValue[context]
        } set: { navigation in
            saved.wrappedValue[context] = navigation
        }
    }

    /// The contexts that can still be shown: the accounts signed in, and the server read without one.
    private var remainingContexts: [ReaderContext] {
        session.accounts.map(\.context) + [session.server?.context].compactMap { $0 }
    }

    /// Drops the stacks of the accounts signed out and of a server no longer read, also when restoring the scene.
    private func dropRemovedContexts() {
        let contexts = remainingContexts
        localTimelineNavigations.keep(only: contexts)
        federatedTimelineNavigations.keep(only: contexts)
    }

    /// The medium the media viewer shows.
    private var mediaIndex: Binding<Int> {
        Binding {
            mediaViewer?.index ?? 0
        } set: { index in
            mediaViewer?.index = index
        }
    }

    /// The selected tab, which RootNavigation maps to and from what the root shows.
    private var tabSelection: Binding<RootSelection> {
        Binding {
            let tab = navigation.tab(isCompact: isCompact)
            // A destination the server stopped offering shows Home instead.
            if case .destination(let destination) = tab, !availableDestinations.contains(destination) {
                return .destination(.home)
            }
            return tab
        } set: { tab in
            // Keep the restored or selected destination when the container falls back to Home as it rebuilds its tabs.
            let isRebuilding = Date.now.timeIntervalSince(tabsChangedAt) < 1
            if isRebuilding, tab == .destination(.home), navigation.tab(isCompact: isCompact) != tab,
                case .destination(let selected) = navigation.tab(isCompact: isCompact),
                availableDestinations.contains(selected)
            {
                return
            }
            navigation.select(tab: tab)
        }
    }

    /// The stack of the overflow list's tab: the overflow destination open in it, if any.
    private var overflowPath: Binding<[TopLevelDestination]> {
        Binding {
            navigation.overflowPath
        } set: { path in
            navigation.setOverflowPath(path)
        }
    }
}

/// The label of a tab. Its symbol's accessible name is the tab's title, not the symbol's name.
private struct TabLabel: View {
    let title: LocalizedStringKey
    let systemImage: String

    var body: some View {
        Label {
            Text(title)
        } icon: {
            Image(systemName: systemImage)
                .accessibilityLabel(Text(title))
        }
    }
}

/// The destinations that do not fit the compact tab bar, in the order of ADR-0002 §6.
private struct OverflowList: View {
    var body: some View {
        List(RootSelection.overflowDestinations, id: \.self) { destination in
            NavigationLink(value: destination) {
                Label(destination.title, systemImage: destination.systemImage)
            }
        }
        .navigationTitle("More")
    }
}

extension View {
    /// The iPhone Duo's inner display defaults to a vertical tab bar; ADR-0009 §2 asks for the sidebar there.
    @ViewBuilder
    fileprivate func sidebarOnTheInnerDisplay() -> some View {
        if #available(iOS 27.0, *) {
            defaultTabBarPlacement(.sidebar)
        } else {
            self
        }
    }
}

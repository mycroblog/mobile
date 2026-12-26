import AuthenticationServices
import Domain
import Foundation
import SwiftUI

/// The root of a scene: the top-level destinations in the OS tab container, which shows a tab bar in compact width
/// and a sidebar in regular width (ADR-0009 §2).
///
/// Each width uses the reader's order and the server's availability. Compact width reserves the fifth slot
/// for More. What a timeline opened stays with it, in its own tab or in More.
public struct RootView: View {
    @SceneStorage("RootView.socialPaths") private var socialPaths = SocialPaths()
    @SceneStorage("RootView.navigation") private var savedNavigation: String?
    /// The launch of the app that `savedNavigation` was last shown in.
    @SceneStorage("RootView.launch") private var shownLaunch = ""
    @State private var switchingAccounts = false
    @State private var accountChoice: AccountChoice?
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    // The server screen belongs to the scene, above the tab container, so that rebuilding the destinations when the
    // width changes does not close it; whether it is open and the address typed in it are restored with the scene
    // (ADR-0009 §3). A result is not restored: it is looked up again with "Look up".
    @State private var serverLookup: ServerLookupModel?
    @State private var onboarding: ServerLookupModel
    @SceneStorage("RootView.initialAddress") private var initialAddress = ""
    @SceneStorage("RootView.isLookingUpAServer") private var isLookingUpAServer = false
    @SceneStorage("RootView.serverAddress") private var serverAddress = ""
    /// When the set of tabs last changed: at the scene's start and when the width changes. Rebuilding the tabs makes the
    /// tab container select its first tab, which is not the reader's choice.
    @State private var tabsChangedAt = Date.now
    @State private var scrollToTopRequests: [TopLevelDestination: Int] = [:]
    // The media viewer belongs to the scene too, for the same reason.
    @State private var mediaViewer = OpenMediaAction()
    @State private var threadPositions = ThreadPositions()
    @State private var window = ShownContext()
    // The open notifications and posts for each account and the server read without one (ADR-0007 §3).
    @SceneStorage("RootView.notificationNavigations") private var notificationNavigations = ContextNavigations()
    @SceneStorage("RootView.homeNavigations") private var homeNavigations = ContextNavigations()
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
    @State private var terms = TermsConsent()
    @State private var signOutFailed = false
    @State private var toldPostingUnavailable = false

    @Environment(\.supportsMultipleWindows) private var supportsMultipleWindows
    @Environment(\.openWindow) private var openWindow
    @State private var resolvingNotification: ReaderSession.NotificationDestination?
    @Binding private var windowContext: ReaderContext?
    private let session: ReaderSession

    /// The root of a scene, which reads the server of `session` and looks up servers with its lookup.
    public init(session: ReaderSession, windowContext: Binding<ReaderContext?> = .constant(nil)) {
        _windowContext = windowContext
        self.session = session
        _onboarding = State(initialValue: ServerLookupModel(lookup: session.instanceLookup))
    }

    private var instanceLookup: any InstanceLookup { session.instanceLookup }

    private var isCompact: Bool { horizontalSizeClass == .compact }

    /// The context the window shows: its account, or the server read without one.
    private var shownContext: ReaderContext? { session.shownContext(saved: shownAccount) }

    private var layout: NavigationLayout {
        session.navigationLayout(in: shownContext, compact: isCompact)
    }

    private var navigation: RootNavigation {
        get {
            let order = layout
            let start = RootNavigation(selection: .destination(order.first))
            guard let saved = savedNavigation.flatMap(RootNavigation.init(rawValue:)) else {
                return start.resolved(in: order)
            }
            if shownLaunch == session.launch { return saved.resolved(in: order) }
            return saved.launched(in: order, hasOpenScreen: hasOpenScreen(over: saved.selection))
        }
        nonmutating set {
            savedNavigation = newValue.rawValue
            shownLaunch = session.launch
        }
    }

    private func hasOpenScreen(over selection: RootSelection) -> Bool {
        guard let context = shownContext, case .destination(let destination) = selection else { return false }
        return readerNavigation(destination, in: context)?.isOpen == true
            || !socialPaths[context, destination].isEmpty
    }

    /// Keeps where this launch opened, so that closing the screen it restored does not move the window.
    private func settleLaunch() {
        guard shownLaunch != session.launch else { return }
        if savedNavigation != nil { navigation = navigation } else { shownLaunch = session.launch }
    }

    private func badge(_ destination: TopLevelDestination) -> Int {
        switch destination {
        case .notifications: notifications?.unreadCount ?? 0
        case .directMessages: session.social(in: shownContext)?.unreadConversations ?? 0
        default: 0
        }
    }

    private var notifications: NotificationsModel? {
        shownContext.flatMap { session.notifications(in: $0) }
    }

    private func timelineModel(of destination: TopLevelDestination) -> TimelineModel? {
        guard let context = shownContext else { return nil }
        if destination == .home { return session.model(of: .home, in: context) }
        guard let timeline = destination.publicTimeline,
            session.publicTimelines(in: context).contains(timeline)
        else { return nil }
        return session.model(of: timeline, in: context)
    }

    private var actions: RootActions {
        RootActions(
            chooseServer: lookUpAServer, switchAccounts: openAccounts,
            open: show,
            show: { shownAccount = $0 },
            signIn: { origin in Task { await signIn(to: origin) } },
            hasUnsentWork: { account in
                guard let outbox = session.outbox else { return session.postingUnavailable }
                return (try? outbox.hasWork(in: account.context)) ?? true
            },
            signOut: { account in
                Task { do { try await session.signOut(account) } catch { signOutFailed = true } }
            }
        )
    }

    private func isReader(_ destination: TopLevelDestination) -> Bool {
        (destination == .notifications && notifications != nil) || timelineModel(of: destination) != nil
    }

    @ViewBuilder private func tabContent(_ destination: TopLevelDestination) -> some View {
        if let source = readerSource(destination), let stack = readerStack(destination, in: source.context) {
            UpdatesOnChange(of: ReaderInputs(model: source.model, navigation: stack.wrappedValue)) {
                ReaderStack(
                    source: source, session: session, navigation: stack,
                    path: readerPath(stack, of: destination, in: source.context), switchAccounts: openAccounts
                )
            }
            .id(source.context)
        } else {
            let path = socialPath(for: destination)
            UpdatesOnChange(of: DestinationInputs(context: shownContext, path: path.wrappedValue, signingIn: signingIn))
            {
                NavigationStack(path: path) {
                    DestinationScreen(
                        destination: destination, session: session, context: shownContext,
                        signingIn: signingIn, actions: actions
                    )
                    .navigationDestination(for: SocialRoute.self, destination: socialDestination)
                }
            }
            .id(shownContext)
        }
    }

    private var more: some View {
        // A timeline or the notifications and what they open are values of the stack of More.
        let path = overflowPath
        let menu = layout.menu
        let badges = menu.map(badge)
        return UpdatesOnChange(
            of: MenuInputs(
                context: shownContext, path: path.wrappedValue, signingIn: signingIn, layout: layout, badges: badges)
        ) {
            NavigationStack(path: path) {
                AlignedList {
                    ForEach(Array(zip(menu, badges)), id: \.0) { destination, badge in
                        NavigationLink(value: SocialRoute.tab(destination)) {
                            Label(destination.title, systemImage: destination.systemImage)
                        }
                        .badge(badge)
                        .menuRowSeparator()
                    }
                }
                .navigationTitle("More")
                .navigationDestination(for: SocialRoute.self, destination: menuDestination)
            }
        }
        .id(shownContext)
    }

    private func readerSource(_ destination: TopLevelDestination) -> ReaderSource? {
        if destination == .notifications, let notifications { return .notifications(notifications) }
        return timelineModel(of: destination).map { .timeline(destination, $0) }
    }

    private func readerStack(_ destination: TopLevelDestination, in context: ReaderContext) -> Binding<PostNavigation>?
    {
        if destination == .notifications, notifications != nil {
            return stack(in: context, of: nil, saved: $notificationNavigations)
        }
        guard let model = timelineModel(of: destination) else { return nil }
        return postNavigation(of: model.timeline, in: context)
    }

    private func readerNavigation(_ destination: TopLevelDestination, in context: ReaderContext) -> PostNavigation? {
        readerStack(destination, in: context)?.wrappedValue
    }

    private var tabs: some View {
        TabView(selection: tabSelection) {
            ForEach(layout.bar, id: \.self) { destination in
                Tab(value: RootSelection.destination(destination)) {
                    tabContent(destination)
                        .environment(\.tabReselection, scrollToTopRequests[destination, default: 0])
                } label: {
                    TabLabel(
                        title: destination.title, systemImage: destination.systemImage,
                        shortTitle: !isCompact && dynamicTypeSize.isAccessibilitySize ? destination.sidebarTitle : nil
                    )
                }
                .badge(badge(destination))
            }
            if !layout.menu.isEmpty {
                Tab(value: RootSelection.overflowList) {
                    more
                } label: {
                    TabLabel(title: "More", systemImage: "ellipsis")
                }
                .badge(layout.menu.reduce(0) { $0 + badge($1) })
            }
        }
        .tabViewStyle(.sidebarAdaptable)
        .sidebarOnTheInnerDisplay()
        .modifier(
            TimelineComposerBar(
                context: navigation.composerContext(shownContext, reader: readerNavigation)
            )
        )
        .environment(\.openMedia, mediaViewer)
        .modifier(KeepsPlaces(positions: threadPositions, screens: window.screens))
        .environment(\.socialModel, session.social(in: shownContext))
        .opensScreens(open)
        .opensLinksInAppBrowser()
        .fullScreenCover(item: $mediaViewer.request) { request in
            MediaViewer(
                media: request.media, index: mediaIndex, calls: session.voiceCalls, close: { mediaViewer.request = nil }
            )
            .opensLinksInAppBrowser()
            // It returns to the preview of the medium shown last.
            .navigationTransition(.zoom(sourceID: request.index, in: request.previews))
            // The viewer closes with its own swipe, which knows of a zoomed image.
            .interactiveDismissDisabled()
        }
        .sheet(isPresented: $switchingAccounts, onDismiss: finishAccountChoice) {
            AccountSwitcher(session: session, context: shownContext, actions: actions) { choice in
                accountChoice = choice
                switchingAccounts = false
            }
        }
        .sheet(item: $serverLookup) { model in
            signInErrors(serverEntry(model, initial: false), inSheet: true)
        }
    }

    /// The session restores the chosen guest server and accounts synchronously. A new window with
    /// neither starts at server entry, without creating a tab container or its destination tasks.
    @ViewBuilder private var start: some View {
        if shownContext == nil {
            serverEntry(onboarding, initial: true)
                .onAppear {
                    if onboarding.address.isEmpty { onboarding.address = initialAddress }
                }
                .onChange(of: onboarding.restorableAddress) { initialAddress = onboarding.restorableAddress }
        } else {
            tabs
        }
    }

    private func serverEntry(_ model: ServerLookupModel, initial: Bool) -> some View {
        NavigationStack {
            ServerLookupScreen(
                model: model,
                choose: { address, instance in
                    guard model.loadedServer?.address == address,
                        let timeline = instance.publicTimelinesForReaders.first
                    else { return }
                    session.choose(address, instance: instance)
                    shownAccount = ReaderSession.readerSelection
                    show(TopLevelDestination(publicTimeline: timeline))
                    serverLookup = nil
                },
                signIn: { address in
                    guard (model.loginLink?.address ?? model.loadedServer?.address) == address else { return }
                    Task { await signIn(to: address.origin) }
                },
                signingIn: signingIn, initial: initial, accounts: session.accounts,
                switchTo: { account in
                    guard let link = model.loginLink,
                        link.signedInAccount(in: session.accounts)?.id == account.id,
                        case .show(let id) = AccountChoice.show(account.context).resolve(
                            accounts: session.accounts, guest: session.server?.context)
                    else { return }
                    actions.show(id)
                    serverLookup = nil
                }
            )
        }
    }

    public var body: some View {
        // The bar takes its own room above the tabs. As an inset of theirs it would cover the navigation bars inside
        // them, which only the container that holds them can move. The tabs keep their place, with or without it.
        VStack(spacing: 0) {
            if let call = session.voiceCalls.current, let entry = call.join,
                CallBar.isNeeded(
                    for: call.account.context, room: (call.room ?? call.join?.room)?.id, in: shownContext,
                    at: navigation.selection, over: topRoute)
            {
                CallBar(call: call) { open(call) }.id(entry.session)
            }
            accountPrompts(start)
        }
        .task(id: session.social(in: shownContext).map(ObjectIdentifier.init)) {
            await session.social(in: shownContext)?.observe()
        }
        .modifier(
            PostingPresentation(
                session: session,
                openMessage: { id in
                    guard let shownContext, navigation.selection == .destination(.directMessages),
                        socialPaths[shownContext, .directMessages].isEmpty
                    else { return }
                    socialPaths[shownContext, .directMessages] = [.thread(id)]
                }, account: session.account(of: shownContext))
        )
        .task(id: scenePhase.isOnScreen ? shownContext : nil) {
            guard scenePhase.isOnScreen, let social = session.social(in: shownContext) else { return }
            guard let feeds = social.feeds else { return }
            let refreshes = await feeds.refreshes(for: .reconnect)
            async let observing: Void = social.watchMessages()
            if navigation.selection != .destination(.directMessages) {
                _ = try? await feeds.load(.conversations, cursor: nil, pages: 1)
            }
            for await _ in refreshes {
                // The list of messages reads again as far as the reader had loaded it, now or when it is back.
                social.touch(.conversations)
                if navigation.selection != .destination(.directMessages) {
                    _ = try? await feeds.load(.conversations, cursor: nil, pages: 1)
                }
            }
            await observing
        }
        // The user stream carries both home and notifications, even when neither tab is visible.
        .task(id: scenePhase.isOnScreen ? notifications.map(ObjectIdentifier.init) : nil) {
            guard scenePhase.isOnScreen, let notifications else { return }
            async let observation: Void = notifications.observe()
            await session.model(of: .home, in: notifications.context)?.followWhileVisible()
            await observation
        }
        .task(id: scenePhase.isOnScreen) {
            while scenePhase.isOnScreen, (try? await Task.sleep(for: .seconds(60))) != nil {
                await session.pruneIfDue()
            }
        }
        .modifier(TracksWindow(session: session, window: window, context: shownContext))
        .onAppear {
            if let account = session.account(of: windowContext) { shownAccount = account.id }
            windowContext = shownContext
        }
        .onChange(of: shownContext) { _, context in
            windowContext = context
            if context != nil {
                onboarding.address = ""
                initialAddress = ""
            } else {
                serverLookup = nil
            }
            switchingAccounts = false
            accountChoice = nil
        }
        .task(id: scenePhase == .active ? session.pendingNotification?.tap : nil) {
            guard scenePhase == .active, let destination = session.pendingNotification else { return }
            receive(destination)
        }
        .task(id: resolvingNotification?.tap) {
            guard let destination = resolvingNotification else { return }
            await resolve(destination)
        }
        .modifier(ReaderDisplay(account: session.account(of: shownContext), session: session))
        .onChange(of: serverLookup?.restorableAddress) { _, address in
            serverAddress = address ?? ""
        }
        .onChange(of: serverLookup == nil) { _, isClosed in
            isLookingUpAServer = !isClosed
        }
        .onChange(of: shownContext, initial: true) { openStartScreen() }
        .onAppear(perform: settleLaunch)
        .onAppear(perform: restoreServerLookup)
        .onAppear(perform: dropRemovedContexts)
        .onChange(of: openScreens) { _, open in if let shownContext { window.screens.keep(open, in: shownContext) } }
        .onChange(of: remainingContexts) { dropRemovedContexts() }
        .onChange(of: layout) {
            tabsChangedAt = .now
            let resolved = navigation.rawValue
            if savedNavigation != nil, savedNavigation != resolved { savedNavigation = resolved }
            openStartScreen()
        }
    }

    /// Opens a screen over the one shown, in the same tab, so that going back returns to it.
    private func open(_ route: SocialRoute) {
        guard let context = shownContext, context.isSignedIn,
            case .destination(let destination) = navigation.selection
        else { return }
        if isReader(destination) {
            readerStack(destination, in: context)?.wrappedValue.push(route)
        } else {
            socialPaths[context, destination].append(route)
        }
    }

    /// Shows the screen of `session.startScreen` with nothing else open in its destination. The server may offer the
    /// destination only once its navigation is known, which changes the layout.
    private func openStartScreen() {
        guard let screen = session.startScreen, let context = shownContext, context.isSignedIn else { return }
        let destination = screen.destination
        if let stack = readerStack(destination, in: context) {
            stack.wrappedValue = PostNavigation()
            if case .thread(let id) = screen { stack.wrappedValue.open(id) }
        } else {
            socialPaths[context, destination] = screen.route.map { [$0] } ?? []
        }
        navigation.select(tab: .destination(destination), in: layout)
    }

    /// The screen on top of the tab shown, when it is not the root of the tab.
    private var topRoute: SocialRoute? {
        guard let context = shownContext, case .destination(let destination) = navigation.selection else { return nil }
        return isReader(destination)
            ? readerNavigation(destination, in: context)?.topRoute : socialPaths[context, destination].last
    }

    private func open(_ call: VoiceModel) {
        shownAccount = call.account.id
        socialPaths[call.account.context, .voice] = []
        navigation.select(
            tab: .destination(.voice), in: session.navigationLayout(in: call.account.context, compact: isCompact))
    }

    private func signInErrors(_ content: some View, inSheet: Bool = false) -> some View {
        content
            .alert(
                "Could Not Sign In", isPresented: isShowingSignInFailure(inSheet: inSheet), presenting: signInFailure,
                actions: { failure in
                    if failure.error.canRetry {
                        Button("Try Again") { retrySignIn(to: failure.host ?? shownContext?.host ?? "") }
                        Button("Cancel", role: .cancel) { Task { await session.abandonSignIn() } }
                    } else {
                        Button("OK", role: .cancel) {}
                    }
                },
                message: { failure in Text(failure.message) }
            )
            .sheet(item: termsRequest(inSheet: inSheet)) {
                // The browser opens only after the sheet has closed: one presentation at a time.
                if let origin = terms.closed() { Task { await signIn(to: origin) } }
            } content: { _ in
                TermsScreen { terms.agree() }
            }
    }

    private func accountPrompts(_ content: some View) -> some View {
        signInErrors(content)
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
            .alert("Could Not Sign Out", isPresented: $signOutFailed) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("The account is still on this device. Check the space available and try again.")
            }
            .alert(
                "Posting Is Unavailable",
                isPresented: Binding(
                    get: { session.postingUnavailable && !toldPostingUnavailable },
                    set: { if !$0 { toldPostingUnavailable = true } })
            ) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(
                    "The app could not open your drafts and unsent posts. They are still on this device. Check the space available, then close the app and open it again."
                )
            }
            .onOpenURL { url in
                if LoginLink(parsing: url.absoluteString) != nil {
                    receiveLoginLink(url.absoluteString)
                } else {
                    receiveCallback(url)
                }
            }
            .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                if let url = activity.webpageURL { receiveCallback(url) }
            }
    }

    private func receive(_ destination: ReaderSession.NotificationDestination) {
        let context = destination.context
        guard let account = session.account(of: context), !account.needsSignIn else {
            session.pendingNotification = nil
            return
        }
        if supportsMultipleWindows && shownContext != context && windowContext != context {
            if session.openingWindowForTap != destination.tap {
                session.openingWindowForTap = destination.tap
                openWindow(value: context)
            }
            return
        }
        session.pendingNotification = nil
        // Before the list is shown: it is only on the way to what the alert is about.
        if destination.id != nil { session.notifications(in: context)?.openingAlert = destination.tap }
        switchingAccounts = false
        accountChoice = nil
        shownAccount = account.id
        serverLookup = nil
        mediaViewer.request = nil
        stack(in: context, of: nil, saved: $notificationNavigations).wrappedValue = PostNavigation()
        navigation.select(
            tab: .destination(.notifications), in: session.navigationLayout(in: context, compact: isCompact))
        resolvingNotification = destination
    }

    private func resolve(_ destination: ReaderSession.NotificationDestination) async {
        let context = destination.context
        guard let id = destination.id, let model = session.notifications(in: context) else { return }
        defer { if model.openingAlert == destination.tap { model.openingAlert = nil } }
        guard let item = await model.resolve(id), !Task.isCancelled,
            shownContext == context, navigation.selection == .destination(.notifications),
            !notificationNavigations[context].isOpen
        else { return }
        notificationNavigations[context].open(id)
        await model.markRead(item)
    }

    /// Shows the top-level destination `destination`.
    private func show(_ destination: TopLevelDestination) {
        navigation.select(tab: .destination(destination), in: layout)
    }

    /// Signs in to the server at `origin` in the browser: the server's page, in a session that keeps no cookie, so that
    /// another account of the same server can be added. The window then shows the account.
    private func signIn(to origin: URL) async {
        guard signingIn == nil, terms.allowsSignIn(to: origin) else { return }
        signingIn = ReaderContext(origin: origin).host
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
            signInFailure = SignInFailure(error: error, host: ReaderContext(origin: origin).host)
        } catch {
            // Only the user closing the browser's sheet ends a sign-in silently; anything else is told.
            if case .failed(let failure) = BrowserSignInEnd(error) { signInFailure = SignInFailure(error: failure) }
        }
    }

    /// Goes on with a sign-in that the server has already accepted.
    private func retrySignIn(to host: String) {
        guard signingIn == nil else { return }
        signingIn = host
        Task {
            defer { signingIn = nil }
            do throws(SignInError) {
                shownAccount = try await session.retrySignIn().id
                serverLookup = nil
            } catch {
                signInFailure = SignInFailure(error: error, host: host)
            }
        }
    }

    /// Opening a link does not perform a lookup, change accounts or start authentication.
    private func receiveLoginLink(_ text: String) {
        guard signingIn == nil else { return }
        if shownContext == nil {
            onboarding.address = text
        } else if let serverLookup {
            serverLookup.address = text
        } else {
            switchingAccounts = false
            accountChoice = nil
            mediaViewer.request = nil
            serverLookup = ServerLookupModel(lookup: instanceLookup, address: text)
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

    private func isShowingSignInFailure(inSheet: Bool) -> Binding<Bool> {
        Binding {
            signInFailure != nil && (serverLookup != nil) == inSheet
        } set: {
            if !$0 { signInFailure = nil }
        }
    }

    private func termsRequest(inSheet: Bool) -> Binding<TermsConsent.Request?> {
        Binding {
            (serverLookup != nil) == inSheet ? terms.request : nil
        } set: {
            terms.request = $0
        }
    }

    private var isAskingToSignInAgain: Binding<Bool> {
        Binding {
            signingIn == nil && !session.accountsToSignInAgain.isEmpty
        } set: { isPresented in
            // Asked once per launch; Settings signs the account in again later.
            if !isPresented, let account = session.accountsToSignInAgain.first { session.postponeSignIn(of: account) }
        }
    }

    private func openAccounts() {
        guard signingIn == nil else { return }
        accountChoice = nil
        switchingAccounts = true
    }

    private func finishAccountChoice() {
        defer { accountChoice = nil }
        guard signingIn == nil,
            let action = accountChoice?.resolve(
                accounts: session.accounts, guest: session.server?.context)
        else { return }
        switch action {
        case .show(let id): actions.show(id)
        case .signIn(let origin): actions.signIn(origin)
        case .chooseServer: actions.chooseServer()
        }
    }

    private func lookUpAServer() {
        serverLookup = ServerLookupModel(lookup: instanceLookup)
    }

    /// Opens the server screen again, with the address that was typed, when the scene had it open.
    private func restoreServerLookup() {
        guard shownContext != nil, isLookingUpAServer, serverLookup == nil else { return }
        serverLookup = ServerLookupModel(lookup: instanceLookup, address: serverAddress)
    }

    /// The posts open from `timeline` of `context`, which keeps them while the window shows another context.
    private func postNavigation(of timeline: PublicTimeline, in context: ReaderContext) -> Binding<PostNavigation> {
        let saved =
            switch timeline {
            case .home: $homeNavigations
            case .local: $localTimelineNavigations
            case .federated: $federatedTimelineNavigations
            }
        return stack(in: context, of: timeline, saved: saved)
    }

    /// The stack over the list of `timeline`, or over the notifications without one.
    private func stack(
        in context: ReaderContext, of timeline: PublicTimeline?, saved: Binding<ContextNavigations>
    ) -> Binding<PostNavigation> {
        Binding {
            saved.wrappedValue[context]
        } set: { navigation in
            saved.wrappedValue[context] = navigation
            threadPositions.keep(navigation, of: ThreadPositions.list(timeline, in: context))
        }
    }

    /// The contexts that can still be shown: the accounts signed in, and the server read without one.
    private var remainingContexts: [ReaderContext] {
        session.accounts.map(\.context) + [session.server?.context].compactMap { $0 }
    }

    /// Drops the stacks of the accounts signed out and of a server no longer read, also when restoring the scene.
    private func dropRemovedContexts() {
        let contexts = remainingContexts
        socialPaths.keep(only: contexts)
        notificationNavigations.keep(only: contexts)
        homeNavigations.keep(only: contexts)
        localTimelineNavigations.keep(only: contexts)
        federatedTimelineNavigations.keep(only: contexts)
        threadPositions.keep(only: contexts)
        window.screens.keep(only: contexts)
    }

    /// The screens open in any destination of the shown context.
    private var openScreens: Set<SocialRoute> {
        guard let context = shownContext else { return [] }
        let readers = [
            notificationNavigations, homeNavigations, localTimelineNavigations, federatedTimelineNavigations,
        ]
        return Set(readers.flatMap { $0[context].openScreens })
            .union(TopLevelDestination.allCases.flatMap { socialPaths[context, $0] })
    }

    /// The medium the media viewer shows.
    private var mediaIndex: Binding<Int> {
        Binding {
            mediaViewer.request?.index ?? 0
        } set: { index in
            mediaViewer.request?.index = index
        }
    }

    /// The selected tab, which RootNavigation maps to and from what the root shows.
    private var tabSelection: Binding<RootSelection> {
        let order = layout
        let context = shownContext
        return Binding {
            navigation.tab(in: order)
        } set: { tab in
            guard context == shownContext, layout == order else { return }
            // Ignore the container's automatic first-tab write as its children change.
            if Date.now.timeIntervalSince(tabsChangedAt) < 1, tab == order.firstTab,
                navigation.tab(in: order) != tab
            {
                return
            }
            if let destination = navigation.reselectedDestination(tab, in: order), let context {
                if let reader = readerNavigation(destination, in: context) {
                    if reader.isOpen { return }
                } else if !socialPaths[context, destination].isEmpty {
                    return
                }
                scrollToTopRequests[destination, default: 0] += 1
                return
            }
            navigation.select(tab: tab, in: order)
        }
    }

    /// A screen of the stack of More: a timeline or the notifications, what they opened, or any other screen. The list
    /// says itself which one it is, since it is still shown while the stack goes back to More.
    @ViewBuilder private func menuDestination(_ route: SocialRoute) -> some View {
        let list: TopLevelDestination? = if case .tab(let destination) = route { destination } else { nil }
        if let context = shownContext, let reader = list ?? navigation.overflowDestination,
            let source = readerSource(reader), let stack = readerStack(reader, in: context)
        {
            Group {
                if list != nil {
                    ReaderListScreen(
                        source: source, session: session, navigation: stack,
                        isCovered: stack.wrappedValue.isOpen, switchAccounts: openAccounts)
                } else {
                    ReaderDetailScreen(route: route, source: source, session: session, navigation: stack)
                }
            }
            .opensScreens(as: \.openNotificationRequests) { stack.wrappedValue.openPage($0) }
            .id(context)
        } else {
            socialDestination(route)
        }
    }

    @ViewBuilder private func socialDestination(_ route: SocialRoute) -> some View {
        if case .tab(let destination) = route {
            DestinationScreen(
                destination: destination, session: session, context: shownContext, signingIn: signingIn,
                actions: actions
            )
            .id(shownContext)
        } else if let social = session.social(in: shownContext) {
            SocialDetail(route: route, model: social, session: session)
                .id(shownContext)
        }
    }

    /// What is open over the list of a timeline or the notifications in their own tab.
    private func readerPath(
        _ stack: Binding<PostNavigation>, of destination: TopLevelDestination, in context: ReaderContext
    ) -> Binding<[SocialRoute]> {
        let notifications = destination == .notifications
        return Binding {
            stack.wrappedValue.routes(notifications: notifications)
        } set: { path in
            // Ignore pops from the old stack while a newly selected account replaces it.
            guard context == shownContext, layout.bar.contains(destination) else { return }
            stack.wrappedValue.show(path, notifications: notifications)
        }
    }

    private func socialPath(for destination: TopLevelDestination) -> Binding<[SocialRoute]> {
        let context = shownContext
        return Binding {
            guard session.social(in: context) != nil else { return [] }
            return socialPaths[context, destination]
        } set: { path in
            guard context == shownContext, layout.bar.contains(destination) else { return }
            socialPaths[context, destination] = path
        }
    }

    /// Compact and regular navigation share each destination's account-specific stack.
    private var overflowPath: Binding<[SocialRoute]> {
        let context = shownContext
        let order = layout
        let visible = navigation.overflowDestination
        return Binding {
            guard let destination = navigation.overflowDestination else { return [] }
            if isReader(destination) {
                guard let context, let reader = readerNavigation(destination, in: context) else { return [] }
                return [.tab(destination)] + reader.routes(notifications: destination == .notifications)
            }
            guard session.social(in: context) != nil else { return [.tab(destination)] }
            return [.tab(destination)] + socialPaths[context, destination]
        } set: { path in
            // Ignore pops from the old stack while a newly selected account replaces it.
            guard context == shownContext, layout == order, navigation.overflowDestination == visible,
                navigation.tab(in: layout) == .overflowList
            else { return }
            guard case .tab(let destination) = path.first else {
                guard let old = navigation.overflowDestination else { return }
                if !isReader(old) {
                    navigation.openMenu(nil)
                } else if let context {
                    readerStack(old, in: context)?.wrappedValue.close()
                    navigation.openMenu(nil)
                }
                return
            }
            guard layout.menu.contains(destination) else { return }
            let opened = navigation.overflowDestination != destination
            navigation.openMenu(destination)
            let routes = Array(path.dropFirst())
            if isReader(destination) {
                // Opening the list from More shows the list; what was open over it before is over.
                guard let context, let stack = readerStack(destination, in: context) else { return }
                if opened || routes.isEmpty {
                    stack.wrappedValue.close()
                } else {
                    stack.wrappedValue.show(routes, notifications: destination == .notifications)
                }
            } else {
                socialPaths[context, destination] = routes
            }
        }
    }

}

/// Tells the session what the window shows, and the badge what is unread in every window. It reads what the windows
/// show apart from the root, which would otherwise update every navigation stack once more on each account change.
private struct TracksWindow: ViewModifier {
    let session: ReaderSession
    let window: ShownContext
    let context: ReaderContext?

    func body(content: Content) -> some View {
        content
            .onChange(of: context, initial: true) { _, context in
                window.context = context
                session.track(window)
            }
            .onChange(of: session.unreadNotifications(in: context), initial: true) { _, counts in
                if let counts { session.showUnread?(counts) }
            }
    }
}

/// Content that is made again only when `value` changes, which holds everything it takes from the root. Changing the
/// account makes the root several times in one update, and SwiftUI drops the third update of a navigation stack in one.
///
/// It compares the value itself: SwiftUI also made an `equatable()` view that holds a closure again for an equal value,
/// in some runs of the app and not in others (#256).
private struct UpdatesOnChange<Value: Equatable, Content: View>: View {
    private let value: Value
    private let content: () -> Content
    @State private var kept = KeptContent<Value, Content>()

    init(of value: Value, @ViewBuilder content: @escaping () -> Content) {
        self.value = value
        self.content = content
    }

    var body: some View { MadeContent(kept: kept, revision: kept.update(value, content)) }
}

private final class KeptContent<Value: Equatable, Content: View> {
    private var value: Value?
    private var revision = 0
    private(set) var content: (() -> Content)?

    /// Keeps the content, and returns a number that changes with the value.
    func update(_ value: Value, _ content: @escaping () -> Content) -> Int {
        self.content = content
        if self.value != value {
            self.value = value
            revision += 1
        }
        return revision
    }
}

/// Its fields are the same bits until the revision changes, so SwiftUI leaves it as it is.
private struct MadeContent<Value: Equatable, Content: View>: View {
    let kept: KeptContent<Value, Content>
    let revision: Int

    var body: some View { kept.content?() }
}

private struct ReaderInputs: Equatable {
    let model: ObjectIdentifier
    let navigation: PostNavigation
}

private struct DestinationInputs: Equatable {
    let context: ReaderContext?
    let path: [SocialRoute]
    let signingIn: String?
}

private struct MenuInputs: Equatable {
    let context: ReaderContext?
    let path: [SocialRoute]
    let signingIn: String?
    let layout: NavigationLayout
    let badges: [Int]
}

/// The label of a tab. Its symbol's accessible name is the tab's title, not the symbol's name.
private struct TabLabel: View {
    let title: LocalizedStringKey
    let systemImage: String
    var shortTitle: LocalizedStringKey?

    var body: some View {
        Label {
            Text(shortTitle ?? title)
                .lineLimit(1)
                .truncationMode(.tail)
        } icon: {
            Image(systemName: systemImage)
                .accessibilityLabel(Text(title))
        }
        .accessibilityLabel(Text(title))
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

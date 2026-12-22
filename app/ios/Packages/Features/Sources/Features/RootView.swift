import AuthenticationServices
import Domain
import Foundation
import SwiftUI

/// The root of a scene: the top-level destinations in the OS tab container, which shows a tab bar in compact width
/// and a sidebar in regular width (ADR-0009 §2).
///
/// Each width uses the reader's order and the server's availability. Compact width reserves the fifth slot
/// for More. Reader destinations keep their split views even when reached through More.
public struct RootView: View {
    @SceneStorage("RootView.socialPaths") private var socialPaths = SocialPaths()
    @SceneStorage("RootView.navigation") private var savedNavigation: String?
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
    @State private var mediaViewer: MediaViewerRequest?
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
            let saved = savedNavigation.flatMap(RootNavigation.init(rawValue:))
            return (saved ?? RootNavigation(selection: .destination(order.first))).resolved(in: order)
        }
        nonmutating set { savedNavigation = newValue.rawValue }
    }

    private func badge(_ destination: TopLevelDestination) -> Int {
        switch destination {
        case .notifications: notifications?.snapshot.unreadCount ?? 0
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

    @ViewBuilder private func tabContent(_ destination: TopLevelDestination, fromMenu: Bool = false) -> some View {
        let back: (() -> Void)? = fromMenu ? { navigation.openMenu(nil) } : nil
        if destination == .notifications, let notifications {
            ReaderSplitView(
                source: .notifications(notifications), session: session,
                navigation: stack(in: notifications.context, saved: $notificationNavigations), returnToMenu: back,
                switchAccounts: openAccounts
            )
            .id(notifications.context)
        } else if let model = timelineModel(of: destination) {
            ReaderSplitView(
                source: .timeline(destination, model), session: session,
                navigation: postNavigation(of: model.timeline, in: model.context), returnToMenu: back,
                switchAccounts: openAccounts
            )
            .id(model.context)
        } else {
            NavigationStack(path: socialPath(for: destination)) {
                DestinationScreen(
                    destination: destination, session: session, context: shownContext,
                    signingIn: signingIn, actions: actions
                )
                .navigationDestination(for: SocialRoute.self, destination: socialDestination)
            }
            .id(shownContext)
        }
    }

    @ViewBuilder private var more: some View {
        if let destination = navigation.overflowDestination, isReader(destination) {
            tabContent(destination, fromMenu: true).id(destination)
        } else {
            NavigationStack(path: overflowPath) {
                List(layout.menu, id: \.self) { destination in
                    if isReader(destination) {
                        Button {
                            show(destination)
                        } label: {
                            Label(destination.title, systemImage: destination.systemImage)
                        }
                        .foregroundStyle(.primary)
                        .badge(badge(destination))
                        .menuRowSeparator()
                    } else {
                        NavigationLink(value: SocialRoute.tab(destination)) {
                            Label(destination.title, systemImage: destination.systemImage)
                        }
                        .badge(badge(destination))
                        .menuRowSeparator()
                    }
                }
                .navigationTitle("More")
                .navigationDestination(for: SocialRoute.self, destination: socialDestination)
            }
            .id(shownContext)
        }
    }

    private func readerNavigation(_ destination: TopLevelDestination, in context: ReaderContext) -> PostNavigation? {
        if destination == .notifications, notifications != nil { return notificationNavigations[context] }
        guard let model = timelineModel(of: destination) else { return nil }
        return postNavigation(of: model.timeline, in: context).wrappedValue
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
                context: navigation.composerContext(shownContext, compact: isCompact, reader: readerNavigation)
            )
        )
        .environment(
            \.openMedia,
            OpenMediaAction { item, index in
                mediaViewer = MediaViewerRequest(item: item, index: index)
            }
        )
        .environment(\.socialModel, session.social(in: shownContext))
        .environment(
            \.openEvent,
            OpenEvent { id in
                guard let context = shownContext, context.isSignedIn else { return }
                socialPaths[context, .events] = [.event(id)]
                show(.events)
            }
        )
        .environment(
            \.openVoiceRoom,
            OpenVoiceRoom { id in
                guard let context = shownContext, context.isSignedIn else { return }
                socialPaths[context, .voice] = [.voice(id)]
                show(.voice)
            }
        )
        .environment(
            \.openSocial,
            OpenSocial { route in
                guard case .destination(let tab) = navigation.selection else { return }
                guard let context = shownContext, context.isSignedIn else { return }
                if isReader(tab) {
                    socialPaths[context, .search] = [route]
                    show(.search)
                } else {
                    socialPaths[context, tab].append(route)
                }
            }
        )
        .environment(
            \.openAuthor,
            OpenAuthor { id in
                guard let context = shownContext, context.isSignedIn else { return }
                if case .destination(let tab) = navigation.selection,
                    [.search, .directMessages, .profile, .bookmarks, .favourites, .lists, .announcements].contains(tab)
                {
                    socialPaths[context, tab].append(.profile(id))
                    return
                }
                socialPaths[context, .profile] = id == context.accountID ? [] : [.profile(id)]
                show(.profile)
            }
        )
        .opensLinksInAppBrowser()
        .fullScreenCover(item: $mediaViewer) { request in
            MediaViewer(
                media: request.media, index: mediaIndex, calls: session.voiceCalls, close: { mediaViewer = nil }
            )
            .opensLinksInAppBrowser()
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
        accountPrompts(start)
            .safeAreaInset(edge: .top, spacing: 0) {
                if let call = session.voiceCalls.current, let entry = call.join,
                    navigation.selection != .destination(.voice) || shownContext != call.account.context
                {
                    HStack {
                        Button {
                            shownAccount = call.account.id
                            socialPaths[call.account.context, .voice] = []
                            navigation.select(
                                tab: .destination(.voice),
                                in: session.navigationLayout(in: call.account.context, compact: isCompact))
                        } label: {
                            Label(
                                call.reconnecting ? "Reconnecting…" : "Return to Voice Chat",
                                systemImage: "phone.fill"
                            ).lineLimit(1)
                        }
                        Spacer()
                        if call.mic {
                            Button("Mute", systemImage: "mic.slash") { call.microphone(false) }
                                .labelStyle(.iconOnly)
                        }
                        Button("Leave", systemImage: "phone.down.fill", role: .destructive) { call.stop(notify: true) }
                            .labelStyle(.iconOnly)
                    }
                    .id(entry.session)
                    .padding(.horizontal)
                    .frame(minHeight: 44)
                    .background(.bar)
                }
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
            .task(id: scenePhase == .active ? shownContext : nil) {
                guard scenePhase == .active, let social = session.social(in: shownContext) else { return }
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
            .task(id: scenePhase == .active ? notifications.map(ObjectIdentifier.init) : nil) {
                guard scenePhase == .active, let notifications else { return }
                async let observation: Void = notifications.observe()
                await session.model(of: .home, in: notifications.context)?.followWhileVisible()
                await observation
            }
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
            .onAppear(perform: restoreServerLookup)
            .onAppear(perform: dropRemovedContexts)
            .onChange(of: remainingContexts) { dropRemovedContexts() }
            .onChange(of: layout) {
                tabsChangedAt = .now
                if savedNavigation != nil { savedNavigation = navigation.rawValue }
            }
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
        switchingAccounts = false
        accountChoice = nil
        shownAccount = account.id
        serverLookup = nil
        mediaViewer = nil
        notificationNavigations[context] = PostNavigation()
        navigation.select(
            tab: .destination(.notifications), in: session.navigationLayout(in: context, compact: isCompact))
        resolvingNotification = destination
    }

    private func resolve(_ destination: ReaderSession.NotificationDestination) async {
        let context = destination.context
        guard let id = destination.id, let model = session.notifications(in: context),
            let item = await model.resolve(id), !Task.isCancelled,
            shownContext == context, navigation.selection == .destination(.notifications),
            !notificationNavigations[context].hasDetail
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
        guard signingIn == nil else { return }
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
            mediaViewer = nil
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
        return stack(in: context, saved: saved)
    }

    private func stack(in context: ReaderContext, saved: Binding<ContextNavigations>) -> Binding<PostNavigation> {
        Binding {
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
        socialPaths.keep(only: contexts)
        notificationNavigations.keep(only: contexts)
        homeNavigations.keep(only: contexts)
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
                    if isCompact && reader.isPostOnTop { return }
                } else if !socialPaths[context, destination].isEmpty {
                    return
                }
                scrollToTopRequests[destination, default: 0] += 1
                return
            }
            navigation.select(tab: tab, in: order)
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
            guard let destination = navigation.overflowDestination, !isReader(destination) else { return [] }
            guard session.social(in: context) != nil else { return [.tab(destination)] }
            return [.tab(destination)] + socialPaths[context, destination]
        } set: { path in
            // Ignore pops from the old stack while the split view or a newly selected account replaces it.
            guard context == shownContext, layout == order, navigation.overflowDestination == visible,
                navigation.tab(in: layout) == .overflowList
            else { return }
            guard case .tab(let destination) = path.first else {
                if let old = navigation.overflowDestination, !isReader(old) { navigation.openMenu(nil) }
                return
            }
            guard layout.menu.contains(destination) else { return }
            navigation.openMenu(destination)
            socialPaths[context, destination] = Array(path.dropFirst())
        }
    }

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

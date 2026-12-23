import Domain
import Foundation
import SwiftUI

/// What the destinations ask the root of the scene to do.
struct RootActions {
    /// Opens the screen that looks up a server, to read it or to sign in to it.
    let chooseServer: () -> Void
    let switchAccounts: () -> Void
    /// Shows a top-level destination.
    let open: (TopLevelDestination) -> Void
    /// Shows an account, by its ID, or the server read without one (ReaderSession.readerSelection).
    let show: (String) -> Void
    /// Signs in to the server at an origin.
    let signIn: (URL) -> Void
    /// Whether signing this account out would discard work on this device.
    let hasUnsentWork: (SignedInAccount) -> Bool
    /// Signs an account out, once the control that offered it had it confirmed.
    let signOut: (SignedInAccount) -> Void
}

/// Why a sign-in failed, in plain words.
struct SignInFailure: Hashable {
    let error: SignInError
    /// The server signed in to, when the sign-in began in this window.
    var host: String?

    var message: String {
        switch error {
        case .unreachable: String(localized: "Check the address and your connection, then try again.")
        case .unsupportedServer: String(localized: "This server does not let the app sign in.")
        case .denied: String(localized: "Signing in was not allowed on the server's page.")
        case .mismatchedCallback: String(localized: "The server's answer did not match this sign-in. Try again.")
        case .rateLimited: String(localized: "Too many attempts. Wait a moment, then try again.")
        case .refused(let description):
            description ?? String(localized: "The server refused to sign in. Try again.")
        case .browserFailed: String(localized: "The server's sign-in page could not be opened. Try again in a moment.")
        case .accountNotRead:
            String(localized: "The server accepted the sign-in, but your account could not be loaded.")
        case .notSaved:
            String(
                localized: "The account could not be saved on this device. Check the space available, then try again.")
        }
    }
}

/// The screen of a top-level destination in the account shown by this window.
struct DestinationScreen: View {
    let destination: TopLevelDestination
    let session: ReaderSession
    /// The context the window shows, or nil when there is no server and no account.
    let context: ReaderContext?
    let signingIn: String?
    let actions: RootActions

    var body: some View {
        content.keepsScreen(.tab(destination), in: context).toolbar {
            if destination == .home || destination == .notifications || destination.publicTimeline != nil {
                if let context {
                    ToolbarItem(placement: .topBarTrailing) {
                        ServerInformationButton(session: session, context: context)
                    }
                }
                ToolbarItem(placement: .topBarLeading) {
                    AccountSwitcherButton(
                        account: session.account(of: context), context: context, open: actions.switchAccounts)
                }
            }
        }
    }

    @ViewBuilder private var content: some View {
        switch destination {
        case .home:
            HomeScreen(
                server: session.server,
                account: session.account(of: context),
                context: context,
                firstTimeline: session.publicTimelines(in: context).first,
                signingIn: signingIn,
                actions: actions
            )
        case .localTimeline, .federatedTimeline:
            if let timeline = destination.publicTimeline, let context,
                let model = session.model(of: timeline, in: context)
            {
                TimelineScreen(model: model, title: destination.title)
                    .id(model.context)
            } else {
                DestinationAccess(destination: destination)
            }
        case .settings:
            if let model = session.social(in: context) {
                SocialDetail(route: .accountSettings, model: model, session: session)
            } else {
                DestinationAccess(destination: destination)
            }
        case .notifications:
            if let account = session.account(of: context) {
                // The root shows the list whenever this account can use its store.
                ContentUnavailableView {
                    Label("Notifications Not Available", systemImage: "bell.slash")
                } description: {
                    if account.needsSignIn {
                        Text("\(account.address) was signed out by its server, and its notifications stopped.")
                    } else {
                        Text("Could not open notifications for \(account.address).")
                    }
                } actions: {
                    if signingIn != nil {
                        ProgressView("Signing In…")
                    } else if account.needsSignIn {
                        Button("Sign In Again") { actions.signIn(account.origin) }
                            .buttonStyle(.borderedProminent)
                    }
                }
                .navigationTitle(destination.title)
            } else {
                DestinationAccess(destination: destination, access: access, signingIn: signingIn, actions: actions)
            }
        case .events, .voice:
            if let account = session.account(of: context), !account.needsSignIn {
                if destination == .events {
                    EventsScreen(session: session, account: account).id(account.id)
                } else {
                    VoiceRoomsScreen(session: session, account: account).id(account.id)
                }
            } else {
                DestinationAccess(destination: destination, access: access, signingIn: signingIn, actions: actions)
            }
        case .supporters:
            if let context, let server = session.serverNavigation(in: context) {
                SupportersScreen(session: session, context: context, server: server).id(context)
            }
        case .funding:
            if ServerFinances.areShown, let context, let meter = session.serverNavigation(in: context)?.funding {
                FundingScreen(meter: meter, session: session, context: context)
            }
        case .directMessages, .profile, .bookmarks, .favourites, .lists, .announcements, .search:
            if let model = session.social(in: context) {
                SocialHome(destination: destination, model: model)
                    .id(model.account.context)
            } else {
                DestinationAccess(destination: destination, access: access, signingIn: signingIn, actions: actions)
            }
        }
    }

    /// How the shown context reaches a destination that needs an account.
    private var access: AccountAccess {
        guard let context else { return .noServer }
        if session.account(of: context)?.needsSignIn == true {
            return .signedOut(host: context.host, origin: context.origin)
        }
        if context.isSignedIn { return .signedIn }
        return .signedOut(host: context.host, origin: context.origin)
    }
}

/// Home when no account can read its timeline.
private struct HomeScreen: View {
    let server: ChosenServer?
    /// The account shown, or nil for the server read without one.
    let account: SignedInAccount?
    let context: ReaderContext?
    /// The first public timeline offered to the reader.
    let firstTimeline: PublicTimeline?
    let signingIn: String?
    let actions: RootActions

    var body: some View {
        ContentUnavailableView {
            Label {
                Text(TopLevelDestination.home.title)
            } icon: {
                Image(systemName: TopLevelDestination.home.systemImage)
                    .accessibilityHidden(true)
            }
        } description: {
            Text(description)
        } actions: {
            if signingIn != nil {
                ProgressView("Signing In…")
            } else if context == nil {
                Button("Choose a Server", action: actions.chooseServer)
                    .buttonStyle(.borderedProminent)
            } else if let account, account.needsSignIn {
                Button("Sign In Again") { actions.signIn(account.origin) }
                    .buttonStyle(.borderedProminent)
            } else {
                if account == nil, let server {
                    Button("Sign In to \(server.context.host)") { actions.signIn(server.context.origin) }
                        .buttonStyle(.borderedProminent)
                }
                if let destination = firstTimeline.map(TopLevelDestination.init(publicTimeline:)) {
                    Button {
                        actions.open(destination)
                    } label: {
                        Text("Open \(Text(destination.title))")
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .navigationTitle(TopLevelDestination.home.title)
    }

    private var description: LocalizedStringKey {
        guard let context else { return "Choose a server to read its public timelines, or to sign in to it." }
        guard let account else {
            let host = context.host
            if firstTimeline == nil {
                return
                    "\(host) shares no timeline with everyone. Sign in to read the timelines it shares only with its accounts, if it has any."
            }
            return
                "Sign in to \(host) to read your home timeline, or read its public timelines without signing in."
        }
        if account.needsSignIn {
            return "\(account.address) was signed out by its server, and its notifications stopped."
        }
        return "Could not open the timeline for \(account.address)."
    }
}

/// How the shown context reaches a destination that needs an account.
enum AccountAccess {
    /// An account is shown.
    case signedIn
    /// The server at `origin` is read without an account.
    case signedOut(host: String, origin: URL)
    /// No server is chosen and no account signed in to.
    case noServer
}

/// A route whose account or server is unavailable offers the corresponding sign-in action.
struct DestinationAccess: View {
    let destination: TopLevelDestination
    /// How the shown context reaches the destination, or nil when it needs no account.
    var access: AccountAccess?
    var signingIn: String?
    var actions: RootActions?

    var body: some View {
        ContentUnavailableView {
            Label {
                Text(destination.title)
            } icon: {
                Image(systemName: destination.systemImage)
                    .accessibilityHidden(true)
            }
        } description: {
            switch access {
            case nil, .signedIn:
                Text("This destination is unavailable for the current account or server.")
            case .signedOut(let host, _):
                Text("This needs an account. Sign in to \(host) to use it.")
            case .noServer:
                Text("This needs an account. Choose a server to sign in to.")
            }
        } actions: {
            if let actions {
                if signingIn != nil {
                    ProgressView("Signing In…")
                } else if case .signedOut(let host, let origin) = access {
                    Button("Sign In to \(host)") { actions.signIn(origin) }
                        .buttonStyle(.borderedProminent)
                } else if case .noServer = access {
                    Button("Choose a Server", action: actions.chooseServer)
                        .buttonStyle(.borderedProminent)
                }
            }
        }
        .navigationTitle(destination.title)
    }
}

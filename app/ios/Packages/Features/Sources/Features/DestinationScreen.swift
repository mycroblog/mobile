import AppData
import Domain
import Foundation
import SwiftUI

/// What the destinations ask the root of the scene to do.
struct RootActions {
    /// Opens the screen that looks up a server, to read it or to sign in to it.
    let chooseServer: () -> Void
    /// Shows a top-level destination.
    let open: (TopLevelDestination) -> Void
    /// Shows an account, by its ID, or the server read without one (ReaderSession.readerSelection).
    let show: (String) -> Void
    /// Signs in to the server at an origin.
    let signIn: (URL) -> Void
    /// Signs an account out, once the control that offered it had it confirmed.
    let signOut: (SignedInAccount) -> Void
}

/// Why a sign-in failed, in plain words.
struct SignInFailure: Hashable {
    let error: SignInError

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
        }
    }
}

/// The screen of a top-level destination: its feature, or its placeholder until the feature lands.
struct DestinationScreen: View {
    let destination: TopLevelDestination
    let session: ReaderSession
    /// The context the window shows, or nil when there is no server and no account.
    let context: ReaderContext?
    let signingIn: String?
    let actions: RootActions

    var body: some View {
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
                DestinationPlaceholder(destination: destination)
            }
        case .settings:
            SettingsScreen(session: session, shown: context, signingIn: signingIn, actions: actions)
        case .notifications, .directMessages, .profile, .bookmarks:
            DestinationPlaceholder(destination: destination, access: access, signingIn: signingIn, actions: actions)
        case .search:
            DestinationPlaceholder(destination: destination)
        }
    }

    /// How the shown context reaches a destination that needs an account.
    private var access: AccountAccess {
        guard let context else { return .noServer }
        if context.isSignedIn { return .signedIn }
        return .signedOut(host: context.host, origin: context.origin)
    }
}

/// Home. Without a server or an account, it offers to choose a server; its timeline comes later.
private struct HomeScreen: View {
    let server: ChosenServer?
    /// The account shown, or nil for the server read without one.
    let account: SignedInAccount?
    let context: ReaderContext?
    /// The first public timeline offered, which Home offers to open until it has its own.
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
            // What signing in gives in this version: the timelines a server shares only with its accounts.
            let host = context.host
            if firstTimeline == nil {
                return
                    "\(host) shares no timeline with everyone. Sign in to read the timelines it shares only with its accounts, if it has any."
            }
            return
                "Signing in lets you read the timelines \(host) shares only with its accounts, if it has any. Until then, read the ones it shares with everyone."
        }
        if account.needsSignIn {
            return "\(account.address) was signed out by its server, and its notifications stopped."
        }
        return "Signed in as \(account.address). The posts of the accounts you follow come to Home later."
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

/// The screen of a destination this app does not show yet. For a destination that needs an account (`access`), a
/// reader without one is told so, with the way to sign in, or to choose a server first. Its symbol is decorative, so
/// VoiceOver skips it.
struct DestinationPlaceholder: View {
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
                Text("This app doesn't show this yet.")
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

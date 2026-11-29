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
    /// Asks to sign an account out.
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
                DestinationPlaceholder(destination: destination, isSignedIn: context?.isSignedIn ?? false)
            }
        case .settings:
            SettingsScreen(session: session, shown: context, signingIn: signingIn, actions: actions)
        default:
            DestinationPlaceholder(destination: destination, isSignedIn: context?.isSignedIn ?? false)
        }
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
        if context == nil { return "Choose a server to read its public timelines, or to sign in to it." }
        guard let account else {
            return "Once you sign in, Home shows the posts of the accounts you follow."
        }
        if account.needsSignIn {
            return "\(account.address) was signed out by its server, and its notifications stopped."
        }
        return "Signed in as \(account.address). The posts of the accounts you follow come to Home later."
    }
}

/// The screen of a destination whose feature has not landed: it says when it comes. Its symbol is decorative, so
/// VoiceOver skips it.
struct DestinationPlaceholder: View {
    let destination: TopLevelDestination
    /// Whether the window shows a signed-in account.
    var isSignedIn = false

    var body: some View {
        ContentUnavailableView {
            Label {
                Text(destination.title)
            } icon: {
                Image(systemName: destination.systemImage)
                    .accessibilityHidden(true)
            }
        } description: {
            if isSignedIn {
                Text("This comes later.")
            } else {
                Text("This comes with signing in.")
            }
        }
        .navigationTitle(destination.title)
    }
}

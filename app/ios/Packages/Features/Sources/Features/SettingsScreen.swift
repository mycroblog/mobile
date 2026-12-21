import Domain
import SwiftUI

/// The Settings destination. The accounts section shows the signed-in accounts and the server read without one,
/// switches the one the window shows, adds an account, and signs one out; the server section changes the server read
/// without an account. The screens it opens belong to the root of the scene, so that they survive the destinations
/// being rebuilt when the width changes.
struct SettingsScreen: View {
    let session: ReaderSession
    /// The context the window shows.
    let shown: ReaderContext?
    let signingIn: String?
    let actions: RootActions
    @State private var isConfirmingSignOut = false

    private func sections(for account: SignedInAccount) -> [AccountSection] {
        let native = AccountSection.allCases.filter { ![.sessions, .apps, .invites].contains($0) }
        guard let server = account.navigation else { return native }
        let available = server.supporterSections(signedIn: true)
        return native.filter { section in
            switch section {
            case .membership, .listing: server.plansEnabled
            case .supporters, .tips, .plans: available.contains(section)
            default: true
            }
        }
    }

    var body: some View {
        List {
            Section {
                ForEach(session.accounts) { account in
                    AccountRow(account: account, isShown: shown == account.context, actions: actions)
                }
                if let server = session.server {
                    Button {
                        actions.show(ReaderSession.readerSelection)
                    } label: {
                        LabeledContent {
                            if shown == server.context {
                                Image(systemName: "checkmark")
                                    .foregroundStyle(.tint)
                                    .accessibilityHidden(true)
                            }
                        } label: {
                            Text("Without an Account")
                            Text(server.context.host)
                        }
                    }
                    .foregroundStyle(.primary)
                    .accessibilityAddTraits(shown == server.context ? .isSelected : [])
                }
                if let signingIn {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text("Signing in to \(signingIn)…")
                            .foregroundStyle(.secondary)
                    }
                    .accessibilityElement(children: .combine)
                } else {
                    Button("Add Account", action: actions.chooseServer)
                }
            } header: {
                Text("Accounts")
            } footer: {
                if session.accounts.count > 1 || (!session.accounts.isEmpty && session.server != nil) {
                    Text("This window shows the account with a checkmark. Swipe an account to sign out.")
                }
            }
            DisplaySettings()
            if let shown, !shown.isSignedIn {
                Section("Server Information") { ServerInformation(session: session, context: shown) }
            }
            if let account = session.account(of: shown) {
                Section("Navigation") {
                    Button("Customize Navigation", systemImage: "list.bullet.indent") {
                        actions.editNavigation(account)
                    }
                    .accessibilityIdentifier("customize-navigation")
                }
                if !account.needsSignIn,
                    let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                {
                    DisclosureGroup("Server Settings in Browser") {
                        Link("Security and sign-in", destination: account.origin.appending(path: "settings/security"))
                        Link("Passkeys", destination: account.origin.appending(path: "settings/security/passkey"))
                        Link(
                            "Two-factor authentication",
                            destination: account.origin.appending(path: "settings/security/two-factor"))
                        Link("Password", destination: account.origin.appending(path: "settings/security/password"))
                        Link("Export data", destination: account.origin.appending(path: "settings/account/export"))
                        Link("Import data", destination: account.origin.appending(path: "settings/account/import"))
                        Link("Move account", destination: account.origin.appending(path: "settings/account/move"))
                        Link(
                            "Automatic post deletion",
                            destination: account.origin.appending(path: "settings/account/auto-delete"))
                        Link(
                            "Account status and appeals",
                            destination: account.origin.appending(path: "settings/account/status"))
                        Link(
                            "Deactivate account",
                            destination: account.origin.appending(path: "settings/account/deactivate"))
                        Link("Delete account", destination: account.origin.appending(path: "settings/account/delete"))
                        Link("Linked accounts", destination: account.origin.appending(path: "settings/linked-accounts"))
                        Link("Invitations", destination: account.origin.appending(path: "settings/invites"))
                        Link(
                            "App registration and access", destination: account.origin.appending(path: "settings/apps"))
                    }
                    Section("Account and Server") {
                        ForEach(sections(for: account), id: \.self) { section in
                            NavigationLink(section.rawValue) {
                                AccountSectionScreen(section: section, tools: tools, origin: account.origin).id(
                                    account.id)
                            }
                        }
                    }
                }
                Section {
                    Button("Sign Out", role: .destructive) { isConfirmingSignOut = true }
                        .confirmsSignOut(of: account, isPresented: $isConfirmingSignOut, actions: actions)
                } footer: {
                    Text("Signs \(HandleText.breakable(account.address)) out of this device.")
                }
            }
            Section {
                if let server = session.server {
                    LabeledContent("Reading", value: server.context.host)
                }
                Button(
                    session.server == nil ? LocalizedStringKey("Choose a Server") : "Change Server",
                    action: actions.chooseServer)
            } header: {
                Text("Server")
            } footer: {
                Text("A server you read without an account.")
            }
        }
        .navigationTitle(TopLevelDestination.settings.title)
    }
}

/// A signed-in account: tapping it shows it in the window; one that has to sign in again says so and offers it.
private struct AccountRow: View {
    let account: SignedInAccount
    let isShown: Bool
    let actions: RootActions
    @State private var isConfirmingSignOut = false

    var body: some View {
        Button {
            if account.needsSignIn {
                actions.signIn(account.origin)
            } else {
                actions.show(account.id)
            }
        } label: {
            LabeledContent {
                if isShown {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            } label: {
                Text(account.displayName)
                HandleText(address: account.address)
                if account.needsSignIn {
                    Text("Signed out by its server; notifications stopped. Tap to sign in again.")
                        .foregroundStyle(.red)
                }
            }
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier("settings-account-\(account.address)")
        .accessibilityAddTraits(isShown ? .isSelected : [])
        // Not the destructive role, which removes the row at once: the sign-out waits for its confirmation.
        .swipeActions {
            Button("Sign Out") { isConfirmingSignOut = true }
                .tint(.red)
        }
        .contextMenu {
            if !account.needsSignIn {
                Button("Show", systemImage: "person.crop.circle") { actions.show(account.id) }
            }
            Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) {
                isConfirmingSignOut = true
            }
        }
        .confirmsSignOut(of: account, isPresented: $isConfirmingSignOut, actions: actions)
    }
}

extension View {
    /// Asks to confirm signing `account` out, from the control this is attached to: in regular width the dialog is a
    /// popover that points at it, rather than a sheet that covers it.
    fileprivate func confirmsSignOut(
        of account: SignedInAccount, isPresented: Binding<Bool>, actions: RootActions
    ) -> some View {
        confirmationDialog(
            "Sign out of \(HandleText.breakable(account.address))?", isPresented: isPresented, titleVisibility: .visible
        ) {
            Button("Sign Out", role: .destructive) { actions.signOut(account) }
        } message: {
            if actions.hasUnsentWork(account) {
                Text("Signing out deletes your drafts and unsent posts for this account and cancels its uploads.")
            } else {
                Text("The app forgets this account and everything it kept of it.")
            }
        }
    }
}

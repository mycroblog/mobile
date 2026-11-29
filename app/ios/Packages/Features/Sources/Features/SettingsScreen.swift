import AppData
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
            if let account = session.account(of: shown) {
                Section {
                    Button("Sign Out", role: .destructive) { actions.signOut(account) }
                } footer: {
                    Text("Signs \(account.address) out of this device.")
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
                Text(account.address)
                if account.needsSignIn {
                    Text("Signed out by its server; notifications stopped. Tap to sign in again.")
                        .foregroundStyle(.red)
                }
            }
        }
        .foregroundStyle(.primary)
        .accessibilityAddTraits(isShown ? .isSelected : [])
        // Not the destructive role, which removes the row at once: the sign-out waits for its confirmation.
        .swipeActions {
            Button("Sign Out") { actions.signOut(account) }
                .tint(.red)
        }
        .contextMenu {
            if !account.needsSignIn {
                Button("Show", systemImage: "person.crop.circle") { actions.show(account.id) }
            }
            Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) {
                actions.signOut(account)
            }
        }
    }
}

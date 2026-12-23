import Domain
import SwiftUI

/// Local preferences never write to the server.
struct SettingsScreen: View {
    let account: SignedInAccount?
    let session: ReaderSession
    let done: () -> Void
    @State private var editing: SignedInAccount?

    var body: some View {
        AlignedList {
            DisplaySettings().id(TabListAnchor.start)
            if let account {
                Section {
                    Button("Customize Navigation", systemImage: "list.bullet.indent") {
                        editing = account
                    }
                    .accessibilityIdentifier("customize-navigation")
                } header: {
                    Text("Tabs and Menu")
                } footer: {
                    Text("Saved on this device for \(HandleText.breakable(account.address)).")
                }
            }
            Section {
                NavigationLink {
                    AboutApp()
                } label: {
                    Label("About mycroblog", systemImage: "info.circle")
                }
                .menuRowSeparator()
                .accessibilityIdentifier("about-app")
            }
        }
        .scrollOnTabReselection(to: TabListAnchor.start)
        .navigationTitle("App Settings")
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Done", action: done)
            }
        }
        .sheet(item: $editing) { account in
            NavigationEditor(session: session, account: account)
        }
    }
}

extension View {
    /// Asks to confirm signing `account` out, from the control this is attached to: in regular width the dialog is a
    /// popover that points at it, rather than a sheet that covers it.
    func confirmsSignOut(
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

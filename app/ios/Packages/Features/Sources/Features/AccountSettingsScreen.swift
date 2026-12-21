import Domain
import SwiftUI

/// Opened only from the signed-in person's own profile. All destinations use this account and origin.
struct AccountSettingsScreen: View {
    let account: SignedInAccount
    let tools: any AccountTools
    let model: SocialModel

    var body: some View {
        List {
            Section {
                preferences(.writing, "square.and.pencil")
                preferences(.reading, "text.book.closed")
                preferences(.language, "globe")
                NavigationLink {
                    List {
                        page(.delivery)
                        page(.requests)
                        page(.subscriptions)
                        community(.notifications, "Notification Requests")
                    }.navigationTitle("Notifications")
                } label: {
                    Label("Notifications", systemImage: "bell")
                }.menuRowSeparator()
            } header: {
                HandleText(address: account.address).textCase(nil)
            } footer: {
                Text("These settings are stored on \(account.context.host) for this account.")
            }
            Section {
                NavigationLink {
                    List {
                        page(.tags)
                        page(.badges)
                        if account.navigation?.plansEnabled != false { page(.listing) }
                    }.navigationTitle("Profile")
                } label: {
                    Label("Profile", systemImage: "person.crop.circle")
                }.menuRowSeparator()
                NavigationLink {
                    List {
                        page(.emojis)
                        page(.emojiRequests)
                        page(.directory)
                    }.navigationTitle("Custom Emoji")
                } label: {
                    Label("Custom Emoji", systemImage: "face.smiling")
                }.menuRowSeparator()
                if account.navigation?.plansEnabled != false {
                    page(.membership, icon: "heart")
                }
            }
            Section {
                NavigationLink {
                    safety
                } label: {
                    Label("Privacy and Safety", systemImage: "hand.raised")
                }.menuRowSeparator()
                NavigationLink {
                    security
                } label: {
                    Label("Sign-In and Security", systemImage: "lock")
                }.menuRowSeparator()
                NavigationLink {
                    data
                } label: {
                    Label("Account Data and Migration", systemImage: "arrow.left.arrow.right")
                }.menuRowSeparator()
            } footer: {
                Text("Links with an arrow open your server in a browser. Check the signed-in account there.")
            }
        }
        .navigationTitle("Account Settings")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var safety: some View {
        List {
            Section("Filters and Blocks") {
                community(.filters, "Keyword Filters")
                community(.mutes, "Muted Accounts")
                page(.domains)
                community(.blocks, "Blocked Accounts")
            }
            Section("Requests") {
                community(.follows, "Follow Requests")
                community(.interactions, "Interaction Requests")
            }
            Section("Reports and Decisions") {
                community(.reports, "My Reports")
                community(.moderation, "Moderation History")
                web("Account Status and Appeals", "account/status")
            }
        }.navigationTitle("Privacy and Safety")
    }

    private var security: some View {
        List {
            Section("Sign-In") {
                web("Security and Sessions", "security")
                web("Passkeys", "security/passkey")
                web("Two-Factor Authentication", "security/two-factor")
                web("Password", "security/password")
            }
            Section("Access") {
                web("Connected Apps", "apps")
                web("Linked Accounts", "linked-accounts")
                web("Invitations", "invites")
            }
        }.navigationTitle("Sign-In and Security")
    }

    private var data: some View {
        List {
            Section("Posts and Data") {
                page(.retention)
                web("Export Data", "account/export")
                web("Import Data", "account/import")
            }
            Section("Migration") {
                page(.aliases)
                web("Move Account", "account/move")
            }
            Section {
                web("Deactivate Account", "account/deactivate")
                web("Delete Account", "account/delete")
            } header: {
                Text("Close Account")
            } footer: {
                Text("These actions affect \(account.address) on the server.")
            }
        }.navigationTitle("Account Data and Migration")
    }

    private func preferences(_ group: PreferenceGroup, _ image: String) -> some View {
        NavigationLink {
            AccountSectionScreen(section: .publishing, tools: tools, origin: account.origin, preferences: group)
        } label: {
            Label(LocalizedStringKey(group.rawValue), systemImage: image)
        }.menuRowSeparator()
    }

    private func page(_ section: AccountSection, icon: String? = nil) -> some View {
        NavigationLink {
            AccountSectionScreen(section: section, tools: tools, origin: account.origin)
        } label: {
            if let icon {
                Label(LocalizedStringKey(section.rawValue), systemImage: icon)
            } else {
                Text(LocalizedStringKey(section.rawValue))
            }
        }.menuRowSeparator()
    }

    private func community(_ page: CommunityRoute, _ name: LocalizedStringKey) -> some View {
        NavigationLink {
            CommunityScreen(model: model, page: page)
        } label: {
            Text(name)
        }.menuRowSeparator()
    }

    private func web(_ title: LocalizedStringKey, _ path: String) -> some View {
        Link(destination: account.origin.appending(path: "settings").appending(path: path)) {
            HStack {
                Text(title)
                Spacer()
                Image(systemName: "arrow.up.right.square").accessibilityLabel("Open in Browser")
            }
        }.menuRowSeparator()
    }
}

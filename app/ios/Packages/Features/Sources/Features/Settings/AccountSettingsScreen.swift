import Domain
import SwiftUI

/// Both the settings destination and the profile open settings for this account and origin.
struct AccountSettingsScreen: View {
    let account: SignedInAccount
    let tools: any AccountTools
    let model: SocialModel
    let session: ReaderSession

    var body: some View {
        AlignedList {
            Section {
                ForEach(PreferenceScreen.Purpose.allCases, id: \.self) { purpose in
                    NavigationLink {
                        PreferenceScreen(purpose: purpose, tools: tools)
                    } label: {
                        Label(purpose.title, systemImage: purpose.symbol)
                    }.menuRowSeparator()
                }
                NavigationLink {
                    NotificationSettings(tools: tools, model: model, session: session)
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
                    AlignedList {
                        link("Featured hashtags") { FeaturedTagsScreen(tools: tools) }
                        link("Profile badges") { BadgesScreen(tools: tools) }
                        if ServerFinances.areShown, account.navigation?.plansEnabled != false {
                            link("Supporter visibility") { SupporterListingScreen(tools: tools) }
                        }
                    }.navigationTitle("Profile")
                } label: {
                    Label("Profile", systemImage: "person.crop.circle")
                }.menuRowSeparator()
                NavigationLink {
                    AlignedList {
                        link("My emoji") { OwnEmojiScreen(tools: tools, browser: settings("custom-emojis")) }
                        link("Emoji requests") { EmojiRequestsScreen(tools: tools, browser: settings("custom-emojis")) }
                        link("Emoji directory") { EmojiDirectoryScreen(tools: tools) }
                    }.navigationTitle("Custom Emoji")
                } label: {
                    Label("Custom Emoji", systemImage: "face.smiling")
                }.menuRowSeparator()
                if ServerFinances.areShown, account.navigation?.plansEnabled != false {
                    NavigationLink {
                        MembershipScreen(tools: tools)
                    } label: {
                        Label("My subscription", systemImage: "heart")
                    }.menuRowSeparator()
                }
            }
            Section("Relationships") {
                community(.blocks, "Blocked Accounts")
                community(.mutes, "Muted Accounts")
                link("Muted Servers") { MutedDomainsScreen(tools: tools, model: model) }
                community(.tags, "Followed Hashtags")
            }
            Section {
                community(.filters, "Keyword Filters")
            }
            Section {
                NavigationLink {
                    security
                } label: {
                    Label("Sign-In and Security", systemImage: "lock")
                }.menuRowSeparator()
                web("Connected Apps", "apps")
                web("Linked Accounts", "linked-accounts")
                web("Invitations", "invites")
            } header: {
                Text("Access")
            }
            Section {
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

    private var security: some View {
        AlignedList {
            Section("Sign-In") {
                web("Security and Sessions", "security")
                web("Passkeys", "security/passkey")
                web("Two-Factor Authentication", "security/two-factor")
                web("Password", "security/password")
            }
        }.navigationTitle("Sign-In and Security")
    }

    private var data: some View {
        AlignedList {
            Section("Reports and Decisions") {
                community(.reports, "My Reports")
                community(.moderation, "Moderation History")
                web("Account Status and Appeals", "account/status")
            }
            Section("Posts and Data") {
                link("Automatic deletion") { RetentionScreen(tools: tools, browser: settings("account/auto-delete")) }
                web("Export Data", "account/export")
                web("Import Data", "account/import")
            }
            Section("Migration") {
                link("Account aliases") { AliasesScreen(tools: tools, browser: settings("account/aliases")) }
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

    private func link(_ title: LocalizedStringKey, @ViewBuilder to destination: () -> some View) -> some View {
        NavigationLink(title, destination: destination).menuRowSeparator()
    }

    private func community(_ page: CommunityRoute, _ name: LocalizedStringKey) -> some View {
        link(name) { CommunityScreen(model: model, page: page) }
    }

    private func web(_ title: LocalizedStringKey, _ path: String) -> some View {
        WebRow(title: title, url: settings(path))
    }

    private func settings(_ path: String) -> URL { account.origin.appending(path: "settings").appending(path: path) }
}

/// The settings that a notification of the server is about.
struct AccountSectionScreen: View {
    let section: AccountSection
    let tools: any AccountTools
    let origin: URL

    var body: some View {
        switch section {
        case .emojiRequests:
            EmojiRequestsScreen(tools: tools, browser: origin.appending(path: "settings/custom-emojis"))
        case .membership:
            MembershipScreen(tools: tools)
        }
    }
}

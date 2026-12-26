import Domain
import SwiftUI

struct AccountSwitcherButton: View {
    let session: ReaderSession
    let context: ReaderContext?
    let open: () -> Void
    @ScaledMetric(relativeTo: .body) private var iconSize: CGFloat = 30
    @ScaledMetric(relativeTo: .body) private var dotSize: CGFloat = 10

    var body: some View {
        let account = session.account(of: context)
        let unreadElsewhere = session.hasUnreadElsewhere(than: context)
        Button(action: open) {
            HStack(spacing: 3) {
                Group {
                    if let account {
                        let side = min(iconSize, 34)
                        AccountAvatar(account: account).frame(width: side, height: side)
                    } else {
                        Image(systemName: "person.crop.circle").font(.title2)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    // No number: it would read as the count of the account that is shown.
                    if unreadElsewhere {
                        let side = min(dotSize, 12)
                        Circle().fill(.red).frame(width: side, height: side)
                            .padding(1.5)
                            .background(.background, in: Circle())
                            .offset(x: 2, y: -2)
                    }
                }
                Image(systemName: "chevron.down").font(.caption2.weight(.semibold))
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel("Switch Account")
        .accessibilityValue(
            Text(
                verbatim: [
                    account?.address ?? context?.host,
                    unreadElsewhere ? String(localized: "Unread notifications on another account") : nil,
                ].compactMap { $0 }.joined(separator: ", "))
        )
        .accessibilityIdentifier("switch-account")
    }
}

struct AccountSwitcher: View {
    let session: ReaderSession
    let context: ReaderContext?
    let actions: RootActions
    let select: (AccountChoice) -> Void
    @State private var signingOut: SignedInAccount?
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 40
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            AlignedList {
                Section {
                    ForEach(session.accounts) { account in
                        HStack {
                            Button {
                                select(.show(account.context))
                            } label: {
                                AccountIdentity(
                                    account: account, isShown: context == account.context,
                                    unread: account.needsSignIn ? 0 : session.unreadCounts[account.context, default: 0])
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(context == account.context ? .isSelected : [])
                            .accessibilityIdentifier("switch-to-\(account.address)")
                            Menu {
                                Button(
                                    "Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive
                                ) {
                                    signingOut = account
                                }
                            } label: {
                                Image(systemName: "ellipsis.circle").font(.title2).padding(12)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Actions for \(account.address)")
                        }
                        .menuRowSeparator()
                        .swipeActions {
                            Button("Sign Out") { signingOut = account }.tint(.red)
                        }
                        .contextMenu {
                            Button("Sign Out", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) {
                                signingOut = account
                            }
                        }
                        .confirmsSignOut(
                            of: account,
                            isPresented: Binding(
                                get: { signingOut?.id == account.id },
                                set: { if !$0, signingOut?.id == account.id { signingOut = nil } }),
                            actions: actions)
                    }
                    if let guest = session.server?.context {
                        Button {
                            select(.show(guest))
                        } label: {
                            HStack {
                                Image(systemName: "globe").frame(width: avatarSize, height: avatarSize)
                                    .accessibilityHidden(true)
                                VStack(alignment: .leading) {
                                    Text("Without an Account")
                                    HandleText(address: guest.host).font(.subheadline).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if context == guest {
                                    Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
                                }
                            }
                        }
                        .foregroundStyle(.primary)
                        .menuRowSeparator()
                        .accessibilityAddTraits(guest == context ? .isSelected : [])
                    }
                }
                Section {
                    if let context {
                        Button {
                            select(.addHere(context))
                        } label: {
                            Label("Sign In to \(HandleText.breakable(context.host))", systemImage: "person.badge.plus")
                        }.menuRowSeparator()
                    }
                    Button("Add Account or Server", systemImage: "plus.circle") { select(.chooseServer) }
                        .menuRowSeparator()
                }
                Section {
                    NavigationLink {
                        SettingsScreen(account: session.account(of: context), session: session) { dismiss() }
                    } label: {
                        Label("App Settings", systemImage: "gearshape")
                    }
                    .menuRowSeparator()
                    .accessibilityIdentifier("app-settings")
                }
            }
            .navigationTitle("Switch Account")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", role: .cancel) { dismiss() }
                }
            }
        }
    }
}

struct AccountIdentity: View {
    let account: SignedInAccount
    let isShown: Bool
    let unread: Int
    @ScaledMetric(relativeTo: .body) private var avatarSize: CGFloat = 40

    var body: some View {
        HStack(spacing: 12) {
            AccountAvatar(account: account).frame(width: avatarSize, height: avatarSize)
            VStack(alignment: .leading, spacing: 3) {
                EmojiText(account.displayName).font(.headline)
                HandleText(address: account.address).font(.subheadline).foregroundStyle(.secondary)
                if account.needsSignIn {
                    Text("Signed out by its server; notifications stopped. Tap to sign in again.")
                        .font(.subheadline)
                        .foregroundStyle(.red)
                }
            }
            Spacer()
            if unread > 0 {
                Text(unread, format: .number)
                    .font(.subheadline.weight(.semibold)).monospacedDigit()
                    .foregroundStyle(.white)
                    .padding(.horizontal, 8).padding(.vertical, 2)
                    .background(.red, in: Capsule())
                    .fixedSize()
                    .accessibilityLabel("\(unread) unread notifications")
            }
            if isShown {
                Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
            }
        }
        .contentShape(Rectangle())
    }
}

private struct AccountAvatar: View {
    let account: SignedInAccount

    var body: some View {
        Group {
            if let url = account.avatar {
                Avatar(url: url)
            } else {
                Circle().fill(.tint.opacity(0.15)).overlay {
                    Text(verbatim: String(account.username.prefix(1)).uppercased())
                        .font(.headline).foregroundStyle(.tint)
                        .lineLimit(1)
                }
            }
        }
        .accessibilityHidden(true)
    }
}

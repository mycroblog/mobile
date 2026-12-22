import Domain
import SwiftUI

struct FundingScreen: View {
    let meter: FundingProgress
    let session: ReaderSession
    let context: ReaderContext

    var body: some View {
        List {
            Section {
                ProgressView(value: Double(min(100, max(0, meter.percent))), total: 100) {
                    Text(verbatim: meter.month)
                } currentValueLabel: {
                    Text("\(meter.percent)%")
                }
                .accessibilityValue(Text("\(meter.percent)%"))
                if meter.covered { Label("Target Reached", systemImage: "checkmark.circle") }
            } footer: {
                if meter.estimated { Text("The estimate may change before the billing period closes.") }
            }
            ServerInformation(session: session, context: context)
        }
        .navigationTitle("Funding")
    }
}

extension ReaderSession {
    /// What the server of `context` says of itself, asked as the account when it is signed in.
    func information(in context: ReaderContext) -> (any ServerInformationSource)? {
        if let account = account(of: context), !account.needsSignIn,
            let tools = (accountManager as? any AccountToolAccess)?.tools(for: account)
        {
            return tools
        }
        return (instanceLookup as? any PublicServerAccess)?.information(of: ReaderContext(origin: context.origin))
    }
}

struct SupportersScreen: View {
    let session: ReaderSession
    let context: ReaderContext
    let server: ServerNavigation
    @State private var rows = PagedRows<Account>()
    @Environment(\.openSocial) private var openSocial

    var body: some View {
        let signedIn = session.account(of: context)?.needsSignIn == false
        if server.offersSupporters(signedIn: signedIn), let source = session.information(in: context) {
            SettingsRows(rows: rows, empty: "No supporters to show.", load: { try await source.supporters(cursor: $0) })
            { account in
                if signedIn, let openSocial {
                    Button {
                        openSocial.open(.profile(account.id))
                    } label: {
                        AccountLabel(account: account).frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .foregroundStyle(.primary)
                } else {
                    AccountLabel(account: account)
                }
            }
            .navigationTitle("Supporters")
        } else {
            SettingsUnavailable(browser: nil).navigationTitle("Supporters")
        }
    }
}

private struct DomainRestrictionsScreen: View {
    let source: any ServerInformationSource
    @State private var rows = PagedRows<DomainRestriction>()

    var body: some View {
        SettingsRows(
            rows: rows, empty: "This server restricts no other servers.",
            load: { try await source.domainRestrictions(cursor: $0) }
        ) { restriction in
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: restriction.domain).font(.headline)
                Text(restriction.kind.title).font(.subheadline).foregroundStyle(.secondary)
                if let comment = restriction.comment, !comment.isEmpty {
                    Text(verbatim: comment).font(.subheadline)
                }
            }
            .textSelection(.enabled)
        }
        .navigationTitle("Server domain restrictions")
        .navigationBarTitleDisplayMode(.inline)
    }
}

extension DomainRestriction.Kind {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .limit: "Limited"
        case .suspend: "Suspended"
        }
    }
}

struct ServerInformation: View {
    let session: ReaderSession
    let context: ReaderContext

    var body: some View {
        if let source = session.information(in: context) {
            NavigationLink("About This Server") {
                List { ServerProfileSections(load: source.serverProfile) }.navigationTitle("About This Server")
            }.menuRowSeparator()
            NavigationLink("Server domain restrictions") { DomainRestrictionsScreen(source: source) }.menuRowSeparator()
        }
        Link(destination: context.origin.appending(path: "about/costs")) {
            HStack {
                Text("Server finances").foregroundStyle(.primary)
                Spacer()
                Label("View on the web", systemImage: "arrow.up.right.square")
            }
        }.menuRowSeparator()
    }
}

struct ServerInformationButton: View {
    let session: ReaderSession
    let context: ReaderContext
    @State private var showing = false

    var body: some View {
        Button("Server Information", systemImage: "info.circle") { showing = true }
            .sheet(isPresented: $showing) {
                NavigationStack {
                    List {
                        ServerInformation(session: session, context: context)
                        if let server = session.serverNavigation(in: context),
                            server.offersSupporters(signedIn: context.isSignedIn)
                        {
                            NavigationLink("Supporters") {
                                SupportersScreen(session: session, context: context, server: server)
                            }.menuRowSeparator()
                        }
                    }
                    .navigationTitle(context.host)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { showing = false }
                        }
                    }
                }
                // A profile would open behind this sheet.
                .environment(\.openSocial, nil)
            }
    }
}

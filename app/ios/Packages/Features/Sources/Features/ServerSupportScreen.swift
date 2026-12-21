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
                if let income = meter.income { LabeledContent("Income", value: income) }
                if let target = meter.target { LabeledContent("Target", value: target) }
            } footer: {
                if meter.estimated { Text("The estimate may change before the billing period closes.") }
            }
            ServerInformation(session: session, context: context)
        }
        .navigationTitle("Funding")
    }
}

struct SupportersScreen: View {
    let session: ReaderSession
    let context: ReaderContext
    let server: ServerNavigation

    var body: some View {
        let account = session.account(of: context)
        List {
            if server.plansEnabled {
                Link("Manage Supporter Plan", destination: context.origin.appending(path: "settings/supporter"))
            }
            if server.tipsEnabled {
                Link("Send a Tip", destination: context.origin.appending(path: "settings/supporter/tip"))
            }
            ForEach(server.supporterSections(signedIn: account?.needsSignIn == false), id: \.self) { section in
                SupportSection(section: section) { cursor in
                    if let account, !account.needsSignIn,
                        let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                    {
                        return try await tools.page(section, cursor: cursor)
                    }
                    guard let access = session.instanceLookup as? any PublicSupporterAccess else {
                        throw TimelineLoadError.unreachable
                    }
                    return try await access.supporters(
                        section, in: ReaderContext(origin: context.origin), cursor: cursor)
                }
            }
        }
        .navigationTitle("Supporters")
    }
}

private struct SupportSection: View {
    let section: AccountSection
    let load: (String?) async throws -> AccountToolPage
    @State private var items = [AccountItem]()
    @State private var cursor: String?
    @State private var loading = false
    @State private var failure: String?

    var body: some View {
        Section(LocalizedStringKey(section.rawValue)) {
            ForEach(items.indices, id: \.self) { index in
                let item = items[index]
                VStack(alignment: .leading) {
                    Text(verbatim: item.title)
                    if !item.detail.isEmpty { Text(verbatim: item.detail).foregroundStyle(.secondary) }
                    if section == .about, let url = URL(string: item.target),
                        ["http", "https"].contains(url.scheme?.lowercased() ?? "")
                    {
                        Link("Open Link", destination: url)
                    }
                }
            }
            if loading {
                ProgressView()
            } else if let failure {
                SocialFailure(message: failure) { Task { await fetch() } }
            } else if cursor != nil {
                Button("Load More") { Task { await fetch() } }
            } else if items.isEmpty {
                Text("Nothing to Show").foregroundStyle(.secondary)
            }
        }
        .task { if items.isEmpty { await fetch() } }
    }

    private func fetch() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        failure = nil
        do {
            let page = try await load(cursor)
            try Task.checkCancellation()
            if cursor == nil { items = [] }
            items += page.items
            cursor = cursor == page.cursor ? nil : page.cursor
        } catch {
            if !Task.isCancelled { failure = socialError(error) }
        }
    }
}

struct ServerInformation: View {
    let session: ReaderSession
    let context: ReaderContext

    var body: some View {
        ForEach([AccountSection.about, .costs, .income, .rates, .restrictions], id: \.self) { section in
            NavigationLink(LocalizedStringKey(section.rawValue)) {
                List {
                    SupportSection(section: section) { cursor in
                        if let account = session.account(of: context), !account.needsSignIn,
                            let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                        {
                            return try await tools.page(section, cursor: cursor)
                        }
                        guard let lookup = session.instanceLookup as? any PublicSupporterAccess else {
                            throw TimelineLoadError.unreachable
                        }
                        return try await lookup.supporters(
                            section, in: ReaderContext(origin: context.origin), cursor: cursor)
                    }
                }.navigationTitle(LocalizedStringKey(section.rawValue))
            }
        }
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
                        if let account = session.account(of: context), !account.needsSignIn,
                            let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                        {
                            NavigationLink("Detailed server finances") {
                                AccountSectionScreen(section: .finance, tools: tools, origin: context.origin)
                            }
                        }
                        if let server = session.serverNavigation(in: context),
                            !server.supporterSections(signedIn: context.isSignedIn).isEmpty
                        {
                            NavigationLink("Supporters") {
                                SupportersScreen(session: session, context: context, server: server)
                            }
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
            }
    }
}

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

struct SupportersScreen: View {
    let session: ReaderSession
    let context: ReaderContext
    let server: ServerNavigation

    var body: some View {
        let account = session.account(of: context)
        List {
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

    private func load(_ section: AccountSection, cursor: String?) async throws -> AccountToolPage {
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

    var body: some View {
        ForEach([AccountSection.about, .restrictions], id: \.self) { section in
            NavigationLink(LocalizedStringKey(section.rawValue)) {
                List {
                    if section == .about {
                        ServerProfileSections { try await load(.about, cursor: nil) }
                    } else {
                        SupportSection(section: section) { try await load(section, cursor: $0) }
                    }
                }.navigationTitle(LocalizedStringKey(section.rawValue))
            }.menuRowSeparator()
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
                            !server.supporterSections(signedIn: context.isSignedIn).isEmpty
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
            }
    }
}

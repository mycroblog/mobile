import Domain
import SwiftUI

struct FundingScreen: View {
    let meter: FundingProgress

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
        Section(section.rawValue) {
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

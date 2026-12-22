import Domain
import SwiftUI

/// The timeline of a list, under the name of the list.
struct ListTimeline: View {
    let model: SocialModel
    let id: String
    @State private var lists = StoredItems<AccountList>(.lists)

    private var list: AccountList? { lists.items.first { $0.id == id } }

    var body: some View {
        SocialList(model: model, feed: .list(id)) {
            NavigationLink(value: SocialRoute.community(.members(id))) {
                if let list {
                    Label("Members (\(list.count))", systemImage: "person.2")
                } else {
                    Label("Members", systemImage: "person.2")
                }
            }
        }
        .navigationTitle(list.map { Text(verbatim: $0.name) } ?? Text("List"))
        .task(id: model.version(of: .lists)) {
            await lists.follow(using: model) { try await model.client.lists() }
        }
    }
}

/// Adds followed accounts to a list, several in one visit. The server takes no others.
struct ListMemberPicker: View {
    let model: SocialModel
    let list: String
    @State private var text = ""
    @State private var query = ""
    @State private var people = PagedRows<Account>()
    @State private var members = Set<String>()
    @State private var membersKnown = false
    @State private var saving = Set<String>()
    @State private var failure: String?

    var body: some View {
        List {
            Section {
                ForEach(people.items) { account in row(account) }
                PageFooter(rows: people, empty: query.isEmpty ? "No accounts to show." : "No results.", load: load)
            } footer: {
                Text("You can add only accounts you follow.")
            }
        }
        .navigationTitle("Add to List")
        .searchable(text: $text, prompt: "Search accounts")
        .onSubmit(of: .search) { query = text.trimmingCharacters(in: .whitespacesAndNewlines) }
        .task(id: text) {
            let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
            // A complete address can reach another server. Wait for an explicit submission.
            guard !input.dropFirst().contains("@"), !input.contains("://") else { return }
            if !input.isEmpty {
                do { try await Task.sleep(for: .milliseconds(320)) } catch { return }
            }
            query = input
        }
        .task(id: query) { await load(false) }
        .task { await loadMembers() }
        .loadsRelationships(of: query.isEmpty ? [] : people.items.map(\.id), in: model)
        .alert(
            "Could Not Update List", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(verbatim: failure ?? "")
        }
    }

    private func row(_ account: Account) -> some View {
        let member = members.contains(account.id)
        // The list without a search holds only accounts the reader follows.
        let allowed = member || query.isEmpty || model.relationships[account.id]?.following == true
        return Button {
            toggle(account.id, add: !member)
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    AccountLabel(account: account)
                    if !allowed, model.relationships[account.id] != nil {
                        Text("You don’t follow this account.").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                if saving.contains(account.id) {
                    ProgressView()
                } else if member {
                    Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!allowed || !membersKnown || saving.contains(account.id))
        .opacity(allowed ? 1 : 0.5)
        .accessibilityAddTraits(member ? .isSelected : [])
    }

    private func load(_ more: Bool) async {
        await people.load(more: more) { cursor in
            let feed: SocialFeed = query.isEmpty ? .following(model.account.accountID) : .accounts(query)
            let page = try await model.client.page(feed, cursor: cursor)
            let accounts = page.entries.compactMap { entry -> Account? in
                if case .account(let account) = entry { return account }
                return nil
            }
            return ItemsPage(accounts, cursor: page.nextCursor)
        }
    }

    private func loadMembers() async {
        do {
            // A list has at most 1000 members.
            let all = try await model.client.newest(100, of: .members(list)).page
            members.formUnion(all.entries.map(\.id))
            membersKnown = true
        } catch {
            if !Task.isCancelled { failure = socialError(error) }
        }
    }

    private func toggle(_ id: String, add: Bool) {
        guard saving.insert(id).inserted else { return }
        Task {
            defer { saving.remove(id) }
            do {
                try await model.perform(.member(list: list, account: id, add: add))
                if add { members.insert(id) } else { members.remove(id) }
            } catch { failure = socialError(error) }
        }
    }
}

struct ProfileMemberships: View {
    let model: SocialModel
    let id: String
    @Environment(\.dismiss) private var dismiss
    @State private var lists = [AccountList]()
    @State private var membership = Set<String>()
    @State private var busy = false
    @State private var failure: String?

    var body: some View {
        List {
            ForEach(lists) { list in
                Toggle(
                    list.name,
                    isOn: Binding(
                        get: { membership.contains(list.id) },
                        set: { value in
                            guard !busy else { return }
                            busy = true
                            Task {
                                defer { busy = false }
                                do {
                                    try await model.perform(.member(list: list.id, account: id, add: value))
                                    if value { membership.insert(list.id) } else { membership.remove(list.id) }
                                    failure = nil
                                } catch { failure = socialError(error) }
                            }
                        })
                ).disabled(busy)
            }
            if busy {
                ProgressView()
            } else if let failure {
                SocialFailure(message: failure) { Task { await load() } }
            } else if lists.isEmpty {
                Text("Create a list in Lists to add this account.")
            }
        }
        .navigationTitle("Manage Lists")
        .toolbar { Button("Done") { dismiss() } }
        .task { await load() }
    }

    private func load() async {
        busy = true
        defer { busy = false }
        do {
            let all = try await model.client.lists()
            membership = Set(try await model.client.memberships(account: id).map(\.id))
            lists = all
            failure = nil
        } catch { failure = socialError(error) }
    }
}

/// Follow in a list of accounts. The list reads the relationships of its rows; until one is known there is no button.
struct QuickFollow: View {
    let model: SocialModel
    let account: Account
    @State private var failure: String?
    @State private var confirm = false

    var body: some View {
        if account.id != model.account.accountID {
            let pending = model.pending(.follow(account.id, enabled: true))
            VStack(alignment: .trailing) {
                if let value = model.relationships[account.id], !value.blocking {
                    button(value, following: pending?.enabled ?? value.following)
                        .disabled(pending?.failed == false)
                }
                if let pending, pending.failed { PendingActionRow(model: model, item: pending) }
                if let failure { Text(verbatim: failure).font(.footnote).foregroundStyle(.red) }
            }
            .confirmationDialog("Unfollow this account?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Unfollow", role: .destructive) { submit(false) }
            }
        }
    }

    @ViewBuilder private func button(_ value: Relationship, following: Bool) -> some View {
        if following {
            Button("Unfollow") { confirm = true }
        } else if value.requested {
            Button("Cancel Request") { submit(false) }
        } else if !account.remoteProfile || model.account.remoteFollowing != false {
            Button("Follow") { submit(true) }
        }
    }

    private func submit(_ enabled: Bool) {
        failure = nil
        Task {
            do { try await model.follow(account.id, enabled: enabled) } catch { failure = socialError(error) }
        }
    }
}

struct HomeSuggestions: View {
    let model: SocialModel
    @Environment(\.openAuthor) private var openAuthor
    @State private var suggestions = [Account]()

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !suggestions.isEmpty {
                Text("Suggested Accounts").font(.headline)
                ForEach(suggestions) { account in
                    HStack {
                        Button {
                            openAuthor?.open(account.id)
                        } label: {
                            AccountLabel(account: account)
                        }
                        Spacer()
                        QuickFollow(model: model, account: account).buttonStyle(.bordered)
                    }
                }
            }
        }
        .padding(.horizontal)
        .task {
            do {
                guard try await model.client.profile(nil).following == 0 else {
                    suggestions = []
                    return
                }
                let accounts = Array(try await model.client.suggestedAccounts().prefix(3))
                try await model.loadRelationships(accounts.map(\.id))
                suggestions = accounts
            } catch {}
        }
    }
}

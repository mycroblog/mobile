import Domain
import SwiftUI

struct ListSummary: View {
    let model: SocialModel
    let id: String
    @State private var list: AccountList?
    var body: some View {
        NavigationLink(value: SocialRoute.community(.members(id))) {
            if let list {
                VStack(alignment: .leading) {
                    Text(verbatim: list.name).font(.headline)
                    Text("Members (\(list.count))")
                }
            } else {
                Label("Members", systemImage: "person.2")
            }
        }.task(id: model.revision) { list = try? await model.client.listInfo(id) }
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

struct QuickFollow: View {
    let model: SocialModel
    let account: Account
    @State private var relationship: Relationship?
    @State private var busy = false
    @State private var failure: String?
    @State private var confirm = false

    var body: some View {
        if account.id != model.account.accountID {
            Group {
                if let value = relationship, !value.blocking {
                    if value.following {
                        Button("Unfollow") { confirm = true }
                    } else if value.requested {
                        Button("Cancel Request") { submit(false) }
                    } else if !account.remoteProfile || model.account.remoteFollowing != false {
                        Button("Follow") { submit(true) }
                    }
                } else if relationship == nil && failure == nil {
                    ProgressView()
                }
                if let failure { SocialFailure(message: failure) { Task { await load() } } }
            }.disabled(busy || model.pending(.follow(account.id, enabled: true)) != nil)
                .task(id: model.revision) { await load() }
                .confirmationDialog("Unfollow this account?", isPresented: $confirm) {
                    Button("Unfollow", role: .destructive) { submit(false) }
                }
        }
    }

    private func load() async {
        do {
            relationship = try await model.client.relationship(account.id)
            failure = nil
        } catch { if !Task.isCancelled { failure = socialError(error) } }
    }
    private func submit(_ enabled: Bool) {
        busy = true
        Task {
            defer { busy = false }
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
        }.padding(.horizontal)
            .task(id: model.revision) {
                do {
                    guard try await model.client.profile(nil).following == 0 else {
                        suggestions = []
                        return
                    }
                    suggestions = Array(try await model.client.suggestedAccounts().prefix(3))
                } catch {}
            }
    }
}

import Domain
import SwiftUI

struct RecipientPicker: View {
    let client: any SocialService
    let model: PostComposer
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var matches = [Account]()
    @State private var loading = false
    @State private var error: String?
    @State private var attempt = 0

    private struct Search: Hashable {
        let query: String
        let attempt: Int
    }

    var body: some View {
        AlignedList {
            if loading { ProgressView() }
            if let error { SocialFailure(message: error) { attempt += 1 } }
            if !loading && !query.isEmpty && matches.isEmpty && error == nil {
                ContentUnavailableView.search(text: query)
            }
            ForEach(matches) { account in
                Button {
                    model.addRecipient(account)
                    dismiss()
                } label: {
                    PersonRow(account: account)
                }
                .buttonStyle(.plain)
                .menuRowSeparator()
            }
        }
        .listStyle(.plain)
        .navigationTitle("Add Recipient")
        .searchable(text: $query, prompt: "Name or @name@server")
        .task(id: Search(query: query, attempt: attempt)) {
            matches = []
            error = nil
            let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
            loading = !text.isEmpty
            guard !text.isEmpty else { return }
            defer { if !Task.isCancelled { loading = false } }
            do {
                try await Task.sleep(for: .milliseconds(300))
                let page = try await client.page(.accounts(text), cursor: nil)
                try Task.checkCancellation()
                matches = page.entries.compactMap {
                    guard case .account(let account) = $0, account.id != model.account.accountID, account.handle != nil
                    else { return nil }
                    return account
                }
            } catch {
                if !Task.isCancelled { self.error = socialError(error) }
            }
        }
    }
}

struct InteractionEditor: View {
    @Binding var draft: PostDraft

    var body: some View {
        AlignedForm {
            setting("reply", title: "Replies")
            if draft.visibility != .direct && draft.visibility != .private {
                setting("announce", title: "Boosts")
                setting("quote", title: "Quotes")
            }
            Text("Mentioned accounts can always reply. Visibility still limits who can see the post.")
        }
        .navigationTitle("Interaction Settings")
    }

    private func setting(_ kind: String, title: LocalizedStringKey) -> some View {
        let rule = Binding<PostRule>(
            get: {
                draft.rules[kind] ?? PostRule(automatic: .everyone)
            },
            set: { value in
                var updated = value
                if let manual = value.manual, !value.wider.contains(manual) { updated.manual = nil }
                draft.rules[kind] = updated
            })
        return Section(title) {
            if draft.rules[kind] == nil {
                Button("Customize Account Default") { rule.wrappedValue = PostRule(automatic: .everyone) }
            } else {
                Picker("Automatic", selection: rule.automatic) {
                    ForEach(PostRule.Audience.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                if !rule.wrappedValue.wider.isEmpty {
                    Picker("With Approval", selection: rule.manual) {
                        Text("Nobody Else").tag(nil as PostRule.Audience?)
                        ForEach(rule.wrappedValue.wider, id: \.self) { Text($0.title).tag(Optional($0)) }
                    }
                }
                Button("Use Account Default") { draft.rules[kind] = nil }
            }
        }
    }
}

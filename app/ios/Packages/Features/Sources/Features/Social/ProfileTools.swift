import Domain
import SwiftUI

struct PrivateNoteEditor: View {
    /// Sends the change. The editor stays open until it succeeds.
    let save: (RelationshipAction) async throws -> Void
    private let original: String
    @Environment(\.dismiss) private var dismiss
    @State private var text: String
    @State private var saving = false
    @State private var asking = false
    @State private var failure: String?

    init(note: String, save: @escaping (RelationshipAction) async throws -> Void) {
        _text = State(initialValue: note)
        self.save = save
        original = note
    }

    var body: some View {
        let count = text.unicodeScalars.count
        NavigationStack {
            AlignedForm {
                Section {
                    TextField("Note", text: $text, axis: .vertical).lineLimit(4...20)
                } footer: {
                    HStack(alignment: .firstTextBaseline) {
                        Text("Only you can read this note.")
                        Spacer()
                        Text(verbatim: "\(count.formatted()) / \(2000.formatted())")
                            .foregroundStyle(count > 2000 ? Color.red : Color.secondary)
                    }
                }
                if let failure { Text(verbatim: failure).foregroundStyle(.red) }
                if !original.isEmpty {
                    Button("Delete Note", role: .destructive) { send(.deleteNote) }
                }
            }
            .navigationTitle("Private Note")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if text == original { dismiss() } else { asking = true } }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if saving {
                        ProgressView()
                    } else {
                        Button("Save") { send(.setNote(text)) }
                            .disabled(text == original || text.isEmpty || count > 2000)
                    }
                }
            }
            .disabled(saving)
            .discardGuard(changed: text != original, sending: saving, asking: $asking) { dismiss() }
        }
    }

    private func send(_ action: RelationshipAction) {
        guard !saving else { return }
        saving = true
        failure = nil
        Task {
            defer { saving = false }
            do {
                try await save(action)
                dismiss()
            } catch { failure = socialError(error) }
        }
    }
}

struct AccountSuggestions: View {
    let model: SocialModel
    @State private var rows = PagedRows<Account>()

    var body: some View {
        AlignedList {
            Section("Suggested Accounts") {
                ForEach(rows.items) { account in
                    SocialAccountRow(model: model, feed: .accounts(""), account: account)
                }
                PageFooter(rows: rows, empty: "No Suggestions Right Now", symbol: "person.2", place: .below, load: load)
            }
        }
        .listStyle(.plain)
        .scrollOnTabReselection(to: rows.items.first?.id)
        .loadsRelationships(of: rows.items.map(\.id), in: model)
        .task { await load(false) }
        .refreshable { await load(false) }
    }

    private func load(_ more: Bool) async {
        await rows.load { _ in try await ItemsPage(model.client.suggestedAccounts()) }
    }
}

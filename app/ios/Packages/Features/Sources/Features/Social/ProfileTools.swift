import Domain
import SwiftUI

struct PrivateNoteEditor: View {
    let save: (RelationshipAction) -> Void
    let hasNote: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var text: String

    init(note: String, save: @escaping (RelationshipAction) -> Void) {
        _text = State(initialValue: note)
        self.save = save
        hasNote = !note.isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Note", text: $text, axis: .vertical).lineLimit(4...20)
                } footer: {
                    Text("Only you can read this note. Use up to 2,000 characters.")
                }
                if hasNote {
                    Button("Delete Note", role: .destructive) {
                        save(.deleteNote)
                        dismiss()
                    }
                }
            }
            .navigationTitle("Private Note")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        save(.setNote(text))
                        dismiss()
                    }
                    .disabled(text.isEmpty || text.unicodeScalars.count > 2000)
                }
            }
        }
    }
}

struct AccountSuggestions: View {
    let model: SocialModel
    @State private var rows = PagedRows<Account>()

    var body: some View {
        List {
            Section("Suggested Accounts") {
                ForEach(rows.items) { account in
                    SocialAccountRow(model: model, feed: .accounts(""), account: account)
                }
                PageFooter(rows: rows, empty: "Enter a Search", load: load)
            }
        }
        .scrollOnTabReselection(to: rows.items.first?.id)
        .task(id: model.revision) { await load(false) }
        .refreshable { await load(false) }
    }

    private func load(_ more: Bool) async {
        await rows.load { _ in try await ItemsPage(model.client.suggestedAccounts()) }
    }
}

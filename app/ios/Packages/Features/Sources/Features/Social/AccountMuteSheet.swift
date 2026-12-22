import Domain
import SwiftUI

struct AccountMuteSheet: View {
    let handle: String
    let apply: (RelationshipAction) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var hideNotifications = true

    var body: some View {
        NavigationStack {
            AlignedList {
                Section {
                    Toggle("Also mute notifications", isOn: $hideNotifications)
                } header: {
                    Text(verbatim: handle).textCase(nil)
                }
                Section("Duration") {
                    option("Until I unmute", 0)
                    option("1 hour", 3600)
                    option("1 day", 86400)
                    option("7 days", 604800)
                    option("30 days", 2_592_000)
                }
            }
            .navigationTitle("Mute")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
    }

    private func option(_ title: LocalizedStringKey, _ seconds: Int) -> some View {
        Button(title) {
            dismiss()
            apply(.mute(seconds: seconds, hideNotifications: hideNotifications))
        }
    }
}

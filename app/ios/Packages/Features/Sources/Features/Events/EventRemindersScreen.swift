import Domain
import SwiftUI

struct EventRemindersScreen: View {
    let client: any EventService
    @Environment(\.dismiss) private var dismiss
    @State private var settings = EventReminders()
    @State private var loaded = false
    @State private var loading = false
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            Form {
                if loaded {
                    Section {
                        Toggle("Use Defaults", isOn: $settings.defaults)
                        if settings.defaults {
                            Text("One day and one hour before each event.")
                        } else {
                            ForEach(settings.minutes.indices, id: \.self) { index in
                                LabeledContent("Minutes Before") {
                                    TextField("Minutes", value: $settings.minutes[index], format: .number)
                                        .multilineTextAlignment(.trailing)
                                        .keyboardType(.numberPad)
                                }
                            }
                            .onDelete { settings.minutes.remove(atOffsets: $0) }
                            if settings.minutes.count < 3 {
                                Button("Add Reminder", systemImage: "plus") {
                                    if let value = [15, 60, 1440].first(where: { !settings.minutes.contains($0) }) {
                                        settings.minutes.append(value)
                                    }
                                }
                            }
                            Button("Turn Off Reminders", role: .destructive) { settings.minutes = [] }
                        }
                    } footer: {
                        Text(
                            "For events you answer Going or Maybe. Choose up to three different times from 5 to 10,080 minutes before the start, or remove all reminders."
                        )
                    }
                }
                if loading { ProgressView() }
                if let failure { SocialFailure(message: failure) { Task { await update(save: loaded) } } }
            }
            .navigationTitle("Event Reminders")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await update(save: true) } }
                        .disabled(!loaded || loading || !settings.isValid)
                }
            }
            .task { await update(save: false) }
        }
    }

    private func update(save: Bool) async {
        guard !loading else { return }
        loading = true
        failure = nil
        defer { loading = false }
        do {
            settings = try await client.reminders(save ? settings : nil)
            loaded = true
            if save { dismiss() }
        } catch { if !Task.isCancelled { failure = socialError(error) } }
    }
}

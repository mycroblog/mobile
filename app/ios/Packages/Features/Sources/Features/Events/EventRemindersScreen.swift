import Domain
import SwiftUI

struct EventRemindersScreen: View {
    let client: any EventService
    @Environment(\.dismiss) private var dismiss
    @State private var original: EventReminders?
    @State private var settings = EventReminders()
    @State private var loading = false
    @State private var asking = false
    @State private var failure: String?

    private var loaded: Bool { original != nil }
    private var changed: Bool { original.map { $0 != settings } ?? false }

    var body: some View {
        NavigationStack {
            AlignedForm {
                if loaded { fields.disabled(loading) }
                if loading { ProgressView() }
                if let failure { SocialFailure(message: failure) { Task { await update(save: loaded) } } }
            }
            .navigationTitle("Event Reminders")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if changed { asking = true } else { dismiss() } }.disabled(changed && loading)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await update(save: true) } }
                        .disabled(!changed || loading || !settings.isValid)
                }
            }
            .discardGuard(changed: changed, sending: changed && loading, asking: $asking) { dismiss() }
            .task { await update(save: false) }
        }
    }

    private var fields: some View {
        Section {
            Toggle("Use Defaults", isOn: $settings.defaults)
            if settings.defaults {
                Text("One day and one hour before each event.")
            } else {
                // The times differ from each other, so each one identifies its row.
                ForEach(settings.minutes, id: \.self) { minutes in
                    Picker("Before the Start", selection: choice(minutes)) {
                        ForEach(options(for: minutes), id: \.self) { value in
                            Text(verbatim: EventReminders.name(of: value)).tag(value)
                        }
                    }
                }
                .onDelete { settings.minutes.remove(atOffsets: $0) }
                if settings.minutes.count < 3, let next = options(for: nil).first {
                    Button("Add Reminder", systemImage: "plus") { settings.minutes.append(next) }
                }
                if !settings.minutes.isEmpty {
                    Button("Turn Off Reminders", role: .destructive) { settings.minutes = [] }
                }
            }
        } footer: {
            Text("For events you answer Going or Maybe. Choose up to three times, or none to turn reminders off.")
        }
    }

    private func choice(_ minutes: Int) -> Binding<Int> {
        Binding(
            get: { minutes },
            set: { value in
                guard let index = settings.minutes.firstIndex(of: minutes) else { return }
                settings.minutes[index] = value
            })
    }

    /// The times that no other row has, with the one this row has even when another client chose it.
    private func options(for minutes: Int?) -> [Int] {
        let taken = Set(settings.minutes).subtracting(minutes.map { [$0] } ?? [])
        let all = Set(EventReminders.presets).union(minutes.map { [$0] } ?? [])
        return all.subtracting(taken).sorted()
    }

    private func update(save: Bool) async {
        guard !loading else { return }
        loading = true
        failure = nil
        defer { loading = false }
        do {
            let value = try await client.reminders(save ? settings : nil)
            original = value
            settings = value
            if save { dismiss() }
        } catch { if !Task.isCancelled { failure = socialError(error) } }
    }
}

extension EventReminders {
    static let presets = [5, 15, 30, 60, 180, 1440, 10080]

    /// A duration such as "3 hours", in the largest units that hold it exactly.
    static func name(of minutes: Int) -> String {
        Duration.seconds(minutes * 60).formatted(
            .units(allowed: [.weeks, .days, .hours, .minutes], width: .wide, maximumUnitCount: 2))
    }
}

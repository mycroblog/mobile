import Domain
import SwiftUI

struct EventEditor: View {
    let client: any EventService
    let event: EventInfo?
    let saved: (EventInfo) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var draft: EventDraft
    @State private var dates: [EventTime]
    @State private var polling = false
    @State private var changingDate = false
    @State private var saving = false
    @State private var failure: String?
    @State private var creation = EventCreation()

    init(client: any EventService, event: EventInfo?, saved: @escaping (EventInfo) -> Void) {
        self.client = client
        self.event = event
        self.saved = saved
        let proposed = EventTime(start: Date.now.addingTimeInterval(86400))
        _dates = State(initialValue: [event?.dates ?? proposed])
        _draft = State(initialValue: event?.settings ?? EventDraft(schedule: .fixed(proposed)))
    }

    private var submission: EventDraft {
        var result = draft
        if event != nil && !changingDate {
            result.schedule = .unchanged
        } else if polling {
            result.schedule = .poll(dates)
        } else if let first = dates.first {
            result.schedule = .fixed(first)
        }
        return result
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Title", text: $draft.title)
                    TextField("Description", text: $draft.details, axis: .vertical).lineLimit(3...12)
                }
                schedule
                permissions
                places
                if !submission.isValid(editing: event != nil) {
                    Text("Add a title, check the places and use unique future dates lasting up to seven days.")
                        .foregroundStyle(.secondary)
                }
                if let failure { Text(verbatim: failure).foregroundStyle(.red) }
            }
            .navigationTitle(event == nil ? LocalizedStringKey("New Event") : "Edit Event")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save).disabled(!submission.isValid(editing: event != nil))
                }
            }
            .disabled(saving)
        }
        .interactiveDismissDisabled(saving)
    }

    @ViewBuilder private var schedule: some View {
        Section("Schedule") {
            Picker("Time Zone", selection: $draft.zone) {
                ForEach(TimeZone.knownTimeZoneIdentifiers, id: \.self) { name in Text(verbatim: name).tag(name) }
            }
            if let event {
                Toggle("Change Date", isOn: $changingDate)
                if event.state == .unscheduled && changingDate {
                    Text("Setting a date closes the date poll.")
                }
            } else {
                Toggle("Poll for a Date", isOn: $polling)
            }
            if changingDate || event == nil {
                ForEach(dates.indices, id: \.self) { index in
                    if polling || index == 0 {
                        EventDateFields(dates: $dates[index], zone: draft.zone)
                        if polling && dates.count > 1 {
                            Button("Remove Date", role: .destructive) { dates.remove(at: index) }
                        }
                    }
                }
                if polling && dates.count < 20 {
                    Button("Add Date", systemImage: "plus") {
                        dates.append(EventTime(start: (dates.last?.start ?? .now).addingTimeInterval(86400)))
                    }
                }
            }
        }
    }

    private var permissions: some View {
        Section {
            if event?.organizerAccess != false {
                Picker("Audience", selection: $draft.audience) {
                    ForEach(EventAudience.allCases, id: \.self) { value in Text(value.label).tag(value) }
                }
                Picker("Board Writers", selection: $draft.writers) {
                    Text("Organizer Only").tag(EventWriters.organizer)
                    Text("Organizers").tag(EventWriters.coorganizers)
                    Text("All Readers").tag(EventWriters.readers)
                }
            }
            Toggle("Approve Attendees Automatically", isOn: $draft.automaticApproval)
            Toggle("Show Places to All Viewers", isOn: $draft.discloseToViewers)
            LabeledContent("Capacity") {
                TextField("No limit", value: $draft.capacity, format: .number)
                    .keyboardType(.numberPad)
                    .multilineTextAlignment(.trailing)
            }
        } header: {
            Text("Access")
        } footer: {
            Text(
                "Use 0 for unlimited attendance. Unless shared with all viewers, addresses and links are visible only to approved attendees."
            )
        }
    }

    private var places: some View {
        Section("Places") {
            ForEach($draft.places) { $place in
                Text(place.kind.label).font(.headline)
                if place.kind == .voice {
                    Picker("Speakers", selection: $place.speakers) {
                        Text("Ask to Speak").tag(EventSpeakerPolicy.manual)
                        Text("Everyone").tag(EventSpeakerPolicy.everyone)
                        Text("Followers").tag(EventSpeakerPolicy.followers)
                        Text("Following").tag(EventSpeakerPolicy.following)
                        Text("Mutuals").tag(EventSpeakerPolicy.mutuals)
                    }
                } else {
                    TextField("Name", text: $place.name)
                    if place.kind == .physical { TextField("Address", text: $place.address, axis: .vertical) }
                    TextField(
                        place.kind == .physical ? LocalizedStringKey("Map link (optional)") : "Link", text: $place.url
                    )
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                Button("Remove Place", role: .destructive) {
                    let kind = place.kind
                    draft.places.removeAll { $0.kind == kind }
                }
            }
            if draft.places.count < EventPlace.Kind.allCases.count {
                Menu("Add Place") {
                    ForEach(EventPlace.Kind.allCases, id: \.self) { kind in
                        if !draft.places.contains(where: { $0.kind == kind }) {
                            Button(kind.label) { draft.places.append(EventPlace(kind)) }
                        }
                    }
                }
            }
        }
    }

    private func save() {
        guard !saving else { return }
        saving = true
        let value = submission
        let key = creation.key(for: value)
        Task {
            defer { saving = false }
            do {
                if let event {
                    guard
                        let result = try await client.changeEvent(
                            event.id, .edit(value, organizer: event.organizerAccess), key: key)
                    else { throw TimelineLoadError.invalidAnswer }
                    saved(result)
                } else {
                    saved(try await client.createEvent(value, key: key))
                }
            } catch { failure = socialError(error) }
        }
    }
}

struct EventDateFields: View {
    @Binding var dates: EventTime
    let zone: String

    var body: some View {
        Group {
            DatePicker("Starts", selection: $dates.start)
            DatePicker("Ends", selection: $dates.end, in: dates.start...)
        }
        .environment(\.timeZone, TimeZone(identifier: zone) ?? .current)
        .onChange(of: dates.start) { old, date in
            dates.end = date.addingTimeInterval(max(60, dates.end.timeIntervalSince(old)))
        }
    }
}

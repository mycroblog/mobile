import Domain
import SwiftUI

struct EventEditor: View {
    let client: any EventService
    /// The event to change, or nil for a new one.
    let event: EventInfo?
    /// Whether the account may host voice rooms on its server.
    let hostsVoice: Bool
    let saved: (EventInfo) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var form: EventForm?
    @State private var original: EventForm?
    @State private var loadFailure: String?
    @State private var asking = false
    @State private var saving = false
    @State private var failure: String?
    @State private var creation = EventCreation()

    private var changed: Bool { form != original }

    var body: some View {
        NavigationStack {
            Group {
                if let fields = Binding($form) {
                    EventFields(form: fields, hostsVoice: hostsVoice, failure: failure).disabled(saving)
                } else if let loadFailure {
                    FailureView(message: loadFailure, retry: load)
                } else {
                    ProgressView()
                }
            }
            .navigationTitle(event == nil ? LocalizedStringKey("New Event") : "Edit Event")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if changed { asking = true } else { dismiss() } }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if saving {
                        ProgressView()
                    } else {
                        Button("Save", action: save)
                            .disabled(form?.isValid != true || (event != nil && !changed))
                    }
                }
            }
            .discardGuard(changed: changed, sending: saving, asking: $asking) { dismiss() }
        }
        .task { await load() }
    }

    /// An edit starts from what the server has now, so that it changes nothing another organizer changed meanwhile.
    private func load() async {
        guard form == nil else { return }
        loadFailure = nil
        do {
            var current: EventInfo?
            if let event { current = try await client.event(event.id) }
            guard !Task.isCancelled else { return }
            let value = EventForm(event: current)
            original = value
            form = value
        } catch { if !Task.isCancelled { loadFailure = socialError(error) } }
    }

    private func save() {
        guard !saving, let form else { return }
        saving = true
        failure = nil
        let value = form.submission
        let key = creation.key(for: value)
        Task {
            defer { saving = false }
            do {
                if let event, let mutation = form.mutation {
                    guard let result = try await client.changeEvent(event.id, mutation, key: key) else {
                        throw TimelineLoadError.invalidAnswer
                    }
                    saved(result)
                } else {
                    saved(try await client.createEvent(value, key: key))
                }
            } catch { failure = socialError(error) }
        }
    }
}

private struct EventFields: View {
    @Binding var form: EventForm
    let hostsVoice: Bool
    let failure: String?

    @Environment(\.locale) private var locale

    private var event: EventInfo? { form.base }

    var body: some View {
        AlignedForm {
            Section {
                TextField("Title", text: $form.draft.title)
                TextField("Description", text: $form.draft.details, axis: .vertical).lineLimit(3...12)
            }
            schedule
            permissions
            places
            if !form.isValid {
                Text("Add a title, check the places and use unique future dates lasting up to seven days.")
                    .foregroundStyle(.secondary)
            }
            if let failure { Text(verbatim: failure).foregroundStyle(.red) }
        }
    }

    @ViewBuilder private var schedule: some View {
        Section("Schedule") {
            NavigationLink {
                TimeZonePicker(
                    selection: Binding(
                        get: { form.draft.zone }, set: { if let zone = $0 { form.draft.zone = zone } }),
                    followsDevice: false)
            } label: {
                LabeledContent("Time Zone") { Text(verbatim: ZoneChoice.city(of: form.draft.zone, in: locale)) }
            }
            if let event {
                Toggle("Change Date", isOn: $form.changingDate)
                if event.state == .unscheduled && form.changingDate {
                    Text("Setting a date closes the date poll.")
                }
            } else {
                Toggle("Poll for a Date", isOn: $form.polling)
            }
            if form.changingDate || event == nil {
                ForEach(form.dates) { row in
                    if form.polling || row.id == form.dates.first?.id {
                        EventDateFields(dates: $form.dates.lasting(row).dates, zone: form.draft.zone)
                        if form.polling && form.dates.count > 1 {
                            Button("Remove Date", role: .destructive) { form.dates.removeAll { $0.id == row.id } }
                        }
                    }
                }
                if form.polling && form.dates.count < 20 {
                    Button("Add Date", systemImage: "plus") { form.addDate() }
                }
            }
        }
    }

    private var permissions: some View {
        Section {
            if event?.organizerAccess != false {
                Picker("Audience", selection: $form.draft.audience) {
                    ForEach(EventAudience.allCases, id: \.self) { value in Text(value.label).tag(value) }
                }
                Picker("Board Writers", selection: $form.draft.writers) {
                    Text("Organizer Only").tag(EventWriters.organizer)
                    Text("Organizers").tag(EventWriters.coorganizers)
                    Text("All Readers").tag(EventWriters.readers)
                }
            }
            Toggle("Approve Attendees Automatically", isOn: $form.draft.automaticApproval)
            Toggle("Show Places to All Viewers", isOn: $form.draft.discloseToViewers)
            LabeledContent("Capacity") {
                TextField("No limit", value: $form.draft.capacity, format: .number)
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

    private var addable: [EventPlace.Kind] {
        EventPlace.Kind.allCases.filter { kind in
            (kind != .voice || hostsVoice) && !form.draft.places.contains { $0.kind == kind }
        }
    }

    private var places: some View {
        Section("Places") {
            ForEach(form.draft.places) { place in
                let edited = $form.draft.places.lasting(place)
                Text(place.kind.label).font(.headline)
                if place.kind == .voice {
                    Picker("Speakers", selection: edited.speakers) {
                        Text("Ask to Speak").tag(EventSpeakerPolicy.manual)
                        Text("Everyone").tag(EventSpeakerPolicy.everyone)
                        Text("Followers").tag(EventSpeakerPolicy.followers)
                        Text("Following").tag(EventSpeakerPolicy.following)
                        Text("Mutuals").tag(EventSpeakerPolicy.mutuals)
                    }
                } else {
                    TextField("Name", text: edited.name)
                    if place.kind == .physical { TextField("Address", text: edited.address, axis: .vertical) }
                    TextField(
                        place.kind == .physical ? LocalizedStringKey("Map link (optional)") : "Link", text: edited.url
                    )
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                }
                Button("Remove Place", role: .destructive) {
                    let kind = place.kind
                    form.draft.places.removeAll { $0.kind == kind }
                }
            }
            if !addable.isEmpty {
                Menu("Add Place") {
                    ForEach(addable, id: \.self) { kind in
                        Button(kind.label) { form.draft.places.append(EventPlace(kind)) }
                    }
                }
            }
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

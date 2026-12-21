import Domain
import SwiftUI
import UniformTypeIdentifiers

struct EventDetailScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String
    @State private var detail: EventDetail?
    @State private var unavailable = false

    var body: some View {
        Group {
            if let detail, detail.id == id {
                if let event = detail.event {
                    EventContents(detail: detail, event: event, session: session, account: account)
                } else if let error = detail.error {
                    SocialFailure(message: error) { Task { await detail.refresh() } }
                } else {
                    ProgressView()
                }
            } else if unavailable {
                ContentUnavailableView("Event Unavailable", systemImage: "calendar")
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Event")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: id) {
            guard let client = (session.accountManager as? any EventAccounts)?.eventService(for: account) else {
                unavailable = true
                return
            }
            let model = detail?.id == id ? detail : nil
            let current = model ?? EventDetail(id: id, client: client)
            detail = current
            await current.refresh()
        }
    }
}

private struct EventContents: View {
    let detail: EventDetail
    let event: EventInfo
    let session: ReaderSession
    let account: SignedInAccount
    @Environment(\.openVoiceRoom) private var openVoiceRoom
    @Environment(\.openAuthor) private var openAuthor
    @State private var editing = false
    @State private var canceling = false
    @State private var addingOrganizer = false
    @State private var note = ""
    @State private var exporting = false
    @State private var file: EventCalendarFile?

    var body: some View {
        List {
            overview
            if !event.settings.places.isEmpty || !event.hiddenPlaces.isEmpty { places }
            attendance
            participants
            if event.editable { management }
            if !event.manages, let model = session.social(in: account.context) {
                ReportButton(
                    model: model,
                    target: .event(organizer: event.organizer.id, id: event.id, title: event.settings.title))
            }
            if let error = detail.error {
                SocialFailure(message: error) { Task { await detail.refresh() } }
            }
        }
        .disabled(detail.busy)
        .refreshable { await detail.refresh() }
        .sheet(isPresented: $editing) {
            EventEditor(client: detail.client, event: event) { updated in
                detail.replace(with: updated)
                editing = false
            }
        }
        .sheet(isPresented: $addingOrganizer) {
            EventSearchPeople(detail: detail, coorganizer: true)
        }
        .fileExporter(
            isPresented: $exporting, document: file, contentType: EventCalendarFile.type,
            defaultFilename: "Event.ics"
        ) { result in
            if case .failure = result { detail.error = String(localized: "Could not save the calendar file.") }
            file = nil
        }
    }

    @ViewBuilder private var overview: some View {
        Section {
            Text(verbatim: event.settings.title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            EventDates(dates: event.dates, zone: event.settings.zone, state: event.state)
            if let reason = event.cancellationReason {
                switch reason {
                case "organizer": Text("Canceled by the organizer.")
                case "moderator": Text("Canceled by a moderator.")
                case "organizer_suspended": Text("The organizer’s account was suspended.")
                case "organizer_deleted": Text("The organizer’s account was deleted.")
                default: Text(verbatim: reason)
                }
            }
            if let note = event.cancellation { Text(verbatim: note) }
            if !event.settings.details.isEmpty { Text(event.settings.linkedDescription).textSelection(.enabled) }
            LabeledContent("Audience") { Text(event.settings.audience.label) }
            if event.invited { Label("Invited", systemImage: "envelope") }
            ShareLink(item: account.origin.appending(path: "events").appending(component: event.id))
            if event.hasDate {
                Button("Save Calendar File", systemImage: "calendar.badge.plus") {
                    Task {
                        do {
                            file = EventCalendarFile(data: try await detail.client.calendarFile(event.id))
                            exporting = true
                        } catch { detail.error = socialError(error) }
                    }
                }
            }
            NavigationLink {
                EventCandidatesScreen(detail: detail)
            } label: {
                Label(
                    event.state == .unscheduled ? LocalizedStringKey("Vote on Dates") : "Date Poll",
                    systemImage: "calendar")
            }
        }
    }

    private var places: some View {
        Section("Places") {
            ForEach(event.settings.places) { place in
                VStack(alignment: .leading, spacing: 6) {
                    Text(place.kind.label).font(.headline)
                    if !place.name.isEmpty { Text(verbatim: place.name) }
                    if !place.address.isEmpty { Text(verbatim: place.address).textSelection(.enabled) }
                    if let link = place.link { Link(link.absoluteString, destination: link) }
                    if let room = place.roomID {
                        Button("Open Voice Room") { openVoiceRoom?.open(room) }.disabled(openVoiceRoom == nil)
                    } else if let reason = place.roomUnavailable {
                        switch reason {
                        case "disabled": Text("Voice chat is disabled on this server.")
                        case "not_eligible": Text("The organizer cannot host voice rooms.")
                        case "too_many_rooms": Text("This server has reached its voice room limit.")
                        case "hosting_elsewhere": Text("The organizer is hosting another room.")
                        default: Text("Room unavailable (\(reason)).")
                        }
                    } else if place.kind == .voice {
                        Text("The voice room opens at the start of the event.")
                    }
                }
            }
            ForEach(event.hiddenPlaces, id: \.self) { kind in
                Label("\(Text(kind.label)) · Approval required", systemImage: "lock")
            }
        }
    }

    private var attendance: some View {
        Section {
            if event.canAnswer {
                Menu {
                    ForEach(EventAnswer.allCases, id: \.self) { answer in
                        Button(answer.label) { detail.submit(.answer(answer)) }
                    }
                } label: {
                    LabeledContent("RSVP") { Text(event.answer?.label ?? "Choose") }
                }
            } else if let answer = event.answer {
                LabeledContent("RSVP") { Text(answer.label) }
            }
            if event.answer != nil && event.approved { Label("Approved", systemImage: "checkmark.circle") }
            NavigationLink {
                EventPeopleScreen(detail: detail, people: .attendees)
            } label: {
                LabeledContent("Attendees") {
                    if event.settings.capacity > 0 {
                        Text("\(event.goingCount) of \(event.settings.capacity) going")
                    } else {
                        Text("\(event.goingCount) going")
                    }
                }
            }
            if event.canReadBoard {
                NavigationLink {
                    EventBoardScreen(detail: detail, session: session, account: account)
                } label: {
                    Label("Event Board", systemImage: "text.bubble")
                }
            }
        } footer: {
            if event.canAnswer {
                Text(
                    "Your response is visible to people who can see this event. Respond Going or Maybe to read the board."
                )
            }
        }
    }

    private var participants: some View {
        Section("Organizers") {
            Button {
                openAuthor?.open(event.organizer.id)
            } label: {
                AccountLabel(account: event.organizer)
            }
            ForEach(event.coorganizers) { person in
                Button {
                    openAuthor?.open(person.id)
                } label: {
                    AccountLabel(account: person)
                }
                .swipeActions {
                    if event.organizerAccess && event.editable {
                        Button("Remove Co-organizer", role: .destructive) {
                            detail.submit(.coorganizer(person.id, enabled: false))
                        }
                    }
                }
            }
            if event.organizerAccess && event.editable && event.coorganizers.count < 3 {
                Button("Add Co-organizer", systemImage: "person.badge.plus") { addingOrganizer = true }
            }
        }
    }

    private var management: some View {
        Section("Manage Event") {
            NavigationLink("Invitations") { EventPeopleScreen(detail: detail, people: .invitations) }
            Button("Edit Event", systemImage: "pencil") { editing = true }
            if event.organizerAccess {
                Button("Cancel Event", role: .destructive) { canceling = true }
                    .alert("Cancel this event?", isPresented: $canceling) {
                        TextField("Reason (optional)", text: $note)
                        Button("Cancel Event", role: .destructive) { detail.submit(.cancel(note)) }
                        Button("Keep Event", role: .cancel) {}
                    } message: {
                        Text("The event will stay visible but will no longer accept changes or responses.")
                    }
            }
        }
    }
}

private nonisolated struct EventCalendarFile: FileDocument {
    static let type = UTType(filenameExtension: "ics") ?? .data
    static let readableContentTypes = [type]
    let data: Data

    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

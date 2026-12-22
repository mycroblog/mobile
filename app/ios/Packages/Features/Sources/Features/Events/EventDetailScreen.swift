import Domain
import SwiftUI
import UniformTypeIdentifiers

struct EventDetailScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String

    var body: some View {
        EventLoader(session: session, account: account, id: id) { detail, event, _ in
            EventContents(detail: detail, event: event, session: session, account: account)
        }
        .navigationTitle("Event")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// A screen under the page of an event, which opens by itself when the scene is restored.
struct EventPartScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String
    let part: EventPart

    var body: some View {
        EventLoader(session: session, account: account, id: id) { detail, event, model in
            switch part {
            case .attendees: EventPeopleScreen(detail: detail, people: .attendees)
            case .invitations: EventPeopleScreen(detail: detail, people: .invitations)
            case .dates: EventCandidatesScreen(detail: detail)
            case .ballots(let candidate):
                EventPeopleScreen(detail: detail, people: .ballots(candidate: candidate, filter: nil))
            case .board: EventBoardScreen(event: event, model: model)
            }
        }
    }
}

private struct EventLoader<Content: View>: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String
    @ViewBuilder let content: (EventDetail, EventInfo, SocialModel) -> Content
    @State private var detail: EventDetail?
    @State private var unavailable = false

    var body: some View {
        Group {
            if let detail, detail.id == id, let model = session.social(in: account.context) {
                if let event = detail.event {
                    content(detail, event, model)
                } else if let error = detail.error {
                    FailureView(message: error) { await detail.refresh() }
                } else {
                    ProgressView()
                }
            } else if unavailable {
                ContentUnavailableView("Event Unavailable", systemImage: "calendar")
            } else {
                ProgressView()
            }
        }
        .task(id: id) {
            guard let client = (session.accountManager as? any EventAccounts)?.eventService(for: account),
                let model = session.social(in: account.context)
            else {
                unavailable = true
                return
            }
            let known = detail?.id == id ? detail : nil
            let current = known ?? EventDetail(id: id, client: client, feeds: model.feeds)
            detail = current
            await current.follow()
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
    @State private var scheduling = false
    @State private var removing: Account?
    @State private var file: EventCalendarFile?

    private var link: URL { account.origin.appending(path: "events").appending(component: event.id) }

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
        .refreshable { await detail.refresh() }
        .sheet(isPresented: $editing) {
            EventEditor(client: detail.client, event: event, hostsVoice: account.hostsVoice) { updated in
                Task { await detail.replace(with: updated) }
                editing = false
            }
        }
        .sheet(isPresented: $addingOrganizer) {
            EventSearchPeople(detail: detail, coorganizer: true)
        }
        .sheet(isPresented: $scheduling) {
            EventCalendarEditor(event: event, link: link) { scheduling = false }.ignoresSafeArea()
        }
        .toolbar {
            if event.hasDate {
                ToolbarItem(placement: .secondaryAction) {
                    Button("Save Calendar File", systemImage: "square.and.arrow.down", action: exportFile)
                }
            }
        }
        .confirmationDialog(
            "Remove this co-organizer?",
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            titleVisibility: .visible, presenting: removing
        ) { person in
            Button("Remove Co-organizer", role: .destructive) {
                detail.submit(.coorganizer(person.id, enabled: false))
            }
        } message: { person in
            Text("\(person.handle ?? "") will no longer be able to manage this event.")
        }
        .fileExporter(
            isPresented: $exporting, document: file, contentType: EventCalendarFile.type,
            defaultFilename: "Event.ics"
        ) { result in
            if case .failure = result { detail.error = String(localized: "Could not save the calendar file.") }
            file = nil
        }
    }

    private func exportFile() {
        Task {
            do {
                file = EventCalendarFile(data: try await detail.client.calendarFile(event.id))
                exporting = true
            } catch { detail.error = socialError(error) }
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
                default: Text("This event was canceled.")
                }
            }
            if let note = event.cancellation { Text(verbatim: note) }
            if !event.settings.details.isEmpty { Text(event.settings.linkedDescription).textSelection(.enabled) }
            LabeledContent("Audience") { Text(event.settings.audience.label) }
            if event.invited { Label("Invited", systemImage: "envelope") }
            ShareLink(item: link)
            if event.hasDate {
                Button("Add to Calendar", systemImage: "calendar.badge.plus") { scheduling = true }
            }
            NavigationLink(value: SocialRoute.eventPart(event.id, .dates)) {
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
                        default: Text("The voice room is unavailable.")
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
                    LabeledContent("RSVP") {
                        if case .answer = detail.sending {
                            ProgressView()
                        } else {
                            Text(event.answer?.label ?? "Choose")
                        }
                    }
                }
                .disabled(detail.busy)
            } else if let answer = event.answer {
                LabeledContent("RSVP") { Text(answer.label) }
            }
            if event.answer != nil && event.approved { Label("Approved", systemImage: "checkmark.circle") }
            NavigationLink(value: SocialRoute.eventPart(event.id, .attendees)) {
                LabeledContent("Attendees") {
                    if event.settings.capacity > 0 {
                        Text("\(event.goingCount) of \(event.settings.capacity) going")
                    } else {
                        Text("\(event.goingCount) going")
                    }
                }
            }
            if event.canReadBoard {
                NavigationLink(value: SocialRoute.eventPart(event.id, .board)) {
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
                .swipeActions(allowsFullSwipe: false) {
                    if event.organizerAccess && event.editable {
                        Button("Remove") { removing = person }.tint(.red).disabled(detail.busy)
                    }
                }
                .contextMenu {
                    if event.organizerAccess && event.editable {
                        Button("Remove Co-organizer", systemImage: "person.badge.minus", role: .destructive) {
                            removing = person
                        }
                        .disabled(detail.busy)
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
            NavigationLink("Invitations", value: SocialRoute.eventPart(event.id, .invitations))
            Button("Edit Event", systemImage: "pencil") { editing = true }
            if event.organizerAccess {
                Button("Cancel Event", role: .destructive) { canceling = true }
                    .disabled(detail.busy)
                    .onChange(of: note) { _, text in
                        // The server takes up to 500 characters.
                        if text.unicodeScalars.count > 500 { note = String(text.unicodeScalars.prefix(500)) }
                    }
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

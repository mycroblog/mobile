import Domain
import SwiftUI

struct EventPeopleScreen: View {
    let detail: EventDetail
    let people: EventPeople
    @State private var filter: EventVote?
    @State private var inviting = false

    var body: some View {
        if case .ballots(let candidate, _) = people {
            VStack {
                Picker("Response", selection: $filter) {
                    Text("All").tag(nil as EventVote?)
                    ForEach(EventVote.allCases, id: \.self) { value in Text(value.label).tag(Optional(value)) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal)
                EventPeopleList(detail: detail, people: .ballots(candidate: candidate, filter: filter))
                    .id(filter)
            }
            .navigationTitle("Responses")
        } else {
            EventPeopleList(detail: detail, people: people)
                .navigationTitle(people == .attendees ? LocalizedStringKey("Attendees") : "Invitations")
                .toolbar {
                    if people == .invitations && detail.event?.editable == true {
                        Button("Invite", systemImage: "person.badge.plus") { inviting = true }
                    }
                }
                .sheet(isPresented: $inviting) { EventSearchPeople(detail: detail, coorganizer: false) }
        }
    }
}

private struct EventPeopleList: View {
    let detail: EventDetail
    let people: EventPeople
    @State private var rows = PagedRows<EventPerson>()
    @State private var revoking: EventPerson?
    @Environment(\.openAuthor) private var openAuthor

    var body: some View {
        List {
            if let error = detail.error { Text(verbatim: error).foregroundStyle(.red) }
            ForEach(rows.items) { row($0) }
            PageFooter(rows: rows, empty: "No participants to show.", load: load)
        }
        .confirmationDialog(
            people == .invitations ? "Revoke this invitation?" : "Revoke this approval?",
            isPresented: Binding(get: { revoking != nil }, set: { if !$0 { revoking = nil } }),
            titleVisibility: .visible, presenting: revoking
        ) { person in
            Button(revocation, role: .destructive) {
                detail.submit(people == .invitations ? .revoke(person.id) : .approval(person.id, enabled: false))
            }
        } message: { person in
            if people == .invitations {
                Text("\(person.account.handle ?? "") will no longer be invited.")
            } else {
                Text("\(person.account.handle ?? "") will no longer see the places shown to approved attendees.")
            }
        }
        .task(id: detail.revision) { await load(false) }
        .refreshable { await load(false) }
    }

    private var revocation: LocalizedStringKey {
        people == .invitations ? "Revoke Invitation" : "Revoke Approval"
    }

    private func revocable(_ person: EventPerson) -> Bool {
        guard detail.event?.editable == true else { return false }
        return people == .invitations || (people == .attendees && !person.organizes && person.approved)
    }

    private func row(_ person: EventPerson) -> some View {
        HStack {
            Button {
                openAuthor?.open(person.id)
            } label: {
                AccountLabel(account: person.account)
            }
            .buttonStyle(.plain)
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 4) {
                Group {
                    if let answer = person.answer { Text(answer.label) }
                    if let vote = person.vote { Text(vote.label) }
                    if let invited = person.invitedAt { Text(invited, style: .date) }
                }
                .font(.subheadline).foregroundStyle(.secondary)
                if person.approved { Label("Approved", systemImage: "checkmark.circle").font(.footnote) }
                if people == .attendees, detail.event?.editable == true, person.awaitsApproval {
                    Button("Approve") { detail.submit(.approval(person.id, enabled: true)) }
                        .buttonStyle(.bordered).disabled(detail.busy)
                }
            }
        }
        .swipeActions(allowsFullSwipe: false) {
            if revocable(person) { Button("Revoke") { revoking = person }.tint(.red).disabled(detail.busy) }
        }
        .contextMenu {
            if revocable(person) {
                Button(revocation, systemImage: "xmark", role: .destructive) { revoking = person }
                    .disabled(detail.busy)
            }
        }
    }

    private func load(_ more: Bool) async {
        await rows.load(more: more) { try await detail.client.eventPeople(detail.id, list: people, cursor: $0) }
    }
}

struct EventSearchPeople: View {
    let detail: EventDetail
    let coorganizer: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var search = PeopleSearch()
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                if let error { Text(verbatim: error).foregroundStyle(.red) }
                PeopleSearchResults(search: search) { account in
                    HStack {
                        AccountLabel(account: account)
                        Spacer()
                        Button(coorganizer ? LocalizedStringKey("Add") : "Invite") { send(account) }
                            .buttonStyle(.bordered)
                            .disabled(detail.busy)
                    }
                }
            }
            .navigationTitle(coorganizer ? LocalizedStringKey("Add Co-organizer") : "Invite")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $search.text, prompt: "Search local accounts")
            .task(id: search.request) {
                await search.run { term in
                    let organizers = Set((detail.event.map { [$0.organizer] + $0.coorganizers } ?? []).map(\.id))
                    return try await detail.client.searchInvitees(term).filter { !organizers.contains($0.id) }
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
        }
    }

    private func send(_ account: Account) {
        error = nil
        Task {
            do {
                try await detail.perform(coorganizer ? .coorganizer(account.id, enabled: true) : .invite(account.id))
                dismiss()
            } catch { self.error = socialError(error) }
        }
    }
}

struct EventCandidatesScreen: View {
    let detail: EventDetail
    @State private var candidates = [EventCandidate]()
    @State private var dates = EventTime(start: Date.now.addingTimeInterval(86400))
    @State private var loading = false
    @State private var adding = false
    @State private var failure: String?

    private var open: Bool { detail.event?.state == .unscheduled }
    private var managing: Bool { open && detail.event?.editable == true }
    private var zone: String { detail.event?.settings.zone ?? TimeZone.current.identifier }

    var body: some View {
        List {
            if let error = detail.error { Text(verbatim: error).foregroundStyle(.red) }
            if let failure { SocialFailure(message: failure) { Task { await load() } } }
            if loading && candidates.isEmpty {
                ProgressView()
            } else if candidates.isEmpty && failure == nil {
                Text("No date poll for this event.")
            }
            if managing && candidates.count < 20 {
                Section {
                    DisclosureGroup("Add Date", isExpanded: $adding) {
                        EventDateFields(dates: $dates, zone: zone)
                        Button("Add Date") {
                            detail.submit(.add(dates))
                            adding = false
                        }
                        .disabled(detail.busy || !dates.isValid(at: .now) || candidates.contains { $0.dates == dates })
                    }
                }
            }
            ForEach(candidates) { candidate in
                EventCandidateSection(
                    candidate: candidate, detail: detail, zone: zone, open: open,
                    managing: managing, canWithdraw: candidates.count > 1)
            }
        }
        .navigationTitle("Date Poll")
        .task(id: detail.revision) { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        loading = true
        failure = nil
        defer { if !Task.isCancelled { loading = false } }
        do {
            let result = try await detail.client.candidates(detail.id)
            if !Task.isCancelled { candidates = result }
        } catch { if !Task.isCancelled { failure = socialError(error) } }
    }
}

private struct EventCandidateSection: View {
    let candidate: EventCandidate
    let detail: EventDetail
    let zone: String
    let open: Bool
    let managing: Bool
    let canWithdraw: Bool
    @State private var confirming = false
    @State private var withdrawing = false

    private var day: Date.FormatStyle {
        var style = Date.FormatStyle.dateTime.month().day().weekday().hour().minute()
        style.timeZone = TimeZone(identifier: zone) ?? .current
        return style
    }

    var body: some View {
        Section {
            EventDates(dates: candidate.dates, zone: zone)
            if candidate.confirmed { Label("Confirmed", systemImage: "checkmark.circle") }
            if open {
                Menu {
                    ForEach(EventVote.allCases, id: \.self) { vote in
                        Button(vote.label) { detail.submit(.vote(candidate.id, vote)) }
                    }
                } label: {
                    LabeledContent("Your Vote") {
                        if case .vote(candidate.id, _) = detail.sending {
                            ProgressView()
                        } else {
                            Text(candidate.vote?.label ?? "Choose")
                        }
                    }
                }
                .disabled(detail.busy)
            } else if let vote = candidate.vote {
                LabeledContent("Your Vote") { Text(vote.label) }
            }
            NavigationLink {
                EventPeopleScreen(detail: detail, people: .ballots(candidate: candidate.id, filter: nil))
            } label: {
                Text("\(candidate.yes) yes · \(candidate.maybe) maybe · \(candidate.no) no")
            }
            if managing {
                Button("Confirm Date") { confirming = true }
                    .disabled(detail.busy || candidate.dates.start <= Date.now)
                    .confirmationDialog("Close the poll and confirm this date?", isPresented: $confirming) {
                        Button("Confirm Date") { detail.submit(.confirm(candidate.id)) }
                    }
                if canWithdraw {
                    Button("Withdraw Date", role: .destructive) { withdrawing = true }
                        .disabled(detail.busy)
                        .confirmationDialog(
                            "Withdraw this date?", isPresented: $withdrawing, titleVisibility: .visible
                        ) {
                            Button("Withdraw Date", role: .destructive) { detail.submit(.withdraw(candidate.id)) }
                        } message: {
                            Text("\(candidate.dates.start, format: day) and the votes for it will be removed.")
                        }
                }
            }
        } footer: {
            if open { Text("Everyone who can see this event can see your vote.") }
        }
    }
}

extension EventPerson {
    /// The server approves only those who may come.
    var awaitsApproval: Bool { !organizes && !approved && (answer == .going || answer == .maybe) }
}

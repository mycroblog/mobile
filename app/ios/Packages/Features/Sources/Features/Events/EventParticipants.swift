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
    @Environment(\.openAuthor) private var openAuthor

    var body: some View {
        List {
            if let error = detail.error { Text(verbatim: error).foregroundStyle(.red) }
            ForEach(rows.items) { person in
                VStack(alignment: .leading, spacing: 8) {
                    Button {
                        openAuthor?.open(person.id)
                    } label: {
                        AccountLabel(account: person.account)
                    }
                    .buttonStyle(.plain)
                    if let answer = person.answer { Text(answer.label) }
                    if let vote = person.vote { Text(vote.label) }
                    if let invited = person.invitedAt { Text(invited, style: .date).foregroundStyle(.secondary) }
                    if person.approved { Label("Approved", systemImage: "checkmark.circle") }
                    if detail.event?.editable == true {
                        if people == .attendees && !person.organizes {
                            Button(person.approved ? LocalizedStringKey("Revoke Approval") : "Approve") {
                                detail.submit(.approval(person.id, enabled: !person.approved))
                            }
                            .buttonStyle(.bordered)
                        } else if people == .invitations {
                            Button("Revoke Invitation", role: .destructive) { detail.submit(.revoke(person.id)) }
                                .buttonStyle(.bordered)
                        }
                    }
                }
            }
            PageFooter(rows: rows, empty: "No participants to show.", load: load)
        }
        .disabled(detail.busy)
        .task(id: detail.revision) { await load(false) }
        .refreshable { await load(false) }
    }

    private func load(_ more: Bool) async {
        await rows.load(more: more) { try await detail.client.eventPeople(detail.id, list: people, cursor: $0) }
    }
}

struct EventSearchPeople: View {
    let detail: EventDetail
    let coorganizer: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var search = ""
    @State private var results = [Account]()
    @State private var loading = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                if loading { ProgressView() }
                if let error { Text(verbatim: error).foregroundStyle(.red) }
                if results.isEmpty && !search.isEmpty && !loading && error == nil { Text("No accounts found.") }
                ForEach(results) { account in
                    VStack(alignment: .leading) {
                        AccountLabel(account: account)
                        Button(coorganizer ? LocalizedStringKey("Add Co-organizer") : "Invite") { send(account) }
                            .buttonStyle(.bordered)
                    }
                }
            }
            .disabled(detail.busy)
            .navigationTitle(coorganizer ? LocalizedStringKey("Add Co-organizer") : "Invite")
            .searchable(text: $text, prompt: "Search local accounts")
            .onSubmit(of: .search) { search = text.trimmingCharacters(in: .whitespacesAndNewlines) }
            .onChange(of: text) { _, value in if value.isEmpty { search = "" } }
            .task(id: search) { await lookup() }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
        }
    }

    private func lookup() async {
        results = []
        error = nil
        guard !search.isEmpty else {
            loading = false
            return
        }
        loading = true
        defer { if !Task.isCancelled { loading = false } }
        do {
            let accounts = try await detail.client.searchInvitees(search)
            guard !Task.isCancelled else { return }
            results = accounts.filter { account in
                account.id != detail.event?.organizer.id
                    && !(detail.event?.coorganizers.contains(where: { $0.id == account.id }) ?? false)
            }
        } catch { if !Task.isCancelled { self.error = socialError(error) } }
    }

    private func send(_ account: Account) {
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
            if loading {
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
                        .disabled(!dates.isValid(at: .now) || candidates.contains { $0.dates == dates })
                    }
                }
            }
            ForEach(candidates) { candidate in
                EventCandidateSection(
                    candidate: candidate, detail: detail, zone: zone, open: open,
                    managing: managing, canWithdraw: candidates.count > 1)
            }
        }
        .disabled(detail.busy)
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
                    LabeledContent("Your Vote") { Text(candidate.vote?.label ?? "Choose") }
                }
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
                    .disabled(candidate.dates.start <= Date.now)
                    .confirmationDialog("Close the poll and confirm this date?", isPresented: $confirming) {
                        Button("Confirm Date") { detail.submit(.confirm(candidate.id)) }
                    }
                if canWithdraw {
                    Button("Withdraw Date", role: .destructive) { detail.submit(.withdraw(candidate.id)) }
                }
            }
        } footer: {
            if open { Text("Everyone who can see this event can see your vote.") }
        }
    }
}

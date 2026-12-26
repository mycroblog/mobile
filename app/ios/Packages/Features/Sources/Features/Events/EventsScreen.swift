import Domain
import SwiftUI

struct EventsScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    @State private var client: (any EventService)?
    @State private var scope = EventScope.upcoming
    @State private var creating = false
    @State private var reminders = false
    @Environment(\.openSocial) private var openSocial

    var body: some View {
        Group {
            if let client {
                EventList(
                    client: client, feeds: session.social(in: account.context)?.feeds,
                    reader: account.accountID, scope: $scope
                )
                .id(scope)
                .toolbar {
                    if account.createsEvents != false {
                        ToolbarItem(placement: .primaryAction) {
                            Button("New Event", systemImage: "calendar.badge.plus") { creating = true }
                        }
                    }
                    ToolbarItem(placement: .secondaryAction) {
                        Button("Event Reminders", systemImage: "bell") { reminders = true }
                    }
                }
                .sheet(isPresented: $creating) {
                    EventEditor(client: client, event: nil, hostsVoice: account.hostsVoice) { event in
                        creating = false
                        openSocial?.open(.event(event.id))
                    }
                }
                .sheet(isPresented: $reminders) { EventRemindersScreen(client: client) }
            } else {
                ContentUnavailableView("Events Unavailable", systemImage: "calendar.badge.exclamationmark")
            }
        }
        .navigationTitle("Events")
        .onAppear { client = (session.accountManager as? any EventAccounts)?.eventService(for: account) }
    }
}

private enum EventScope: CaseIterable {
    case upcoming, past, organizing

    var title: LocalizedStringKey {
        switch self {
        case .upcoming: "Upcoming"
        case .past: "Past"
        case .organizing: "Organizing"
        }
    }

    var empty: LocalizedStringKey {
        switch self {
        case .upcoming: "No Upcoming Events"
        case .past: "No Past Events"
        case .organizing: "You Are Not Organizing an Upcoming Event"
        }
    }

    var records: SocialRecordKind {
        switch self {
        case .upcoming: .events
        case .past: .pastEvents
        case .organizing: .ownEvents
        }
    }
}

private struct EventList: View {
    let client: any EventService
    let feeds: (any SocialFeeds)?
    let reader: String
    @Binding var scope: EventScope
    @State private var rows = PagedRows<EventInfo>()
    /// When the newest of the pages was asked for. An event that changed since is not written over.
    @State private var asked = Date.now
    @Environment(\.keptScreen) private var kept

    private var stored: StoredRows<EventInfo> { StoredRows(scope.records) }

    var body: some View {
        AlignedList {
            Picker("Show Events", selection: $scope) {
                ForEach(EventScope.allCases, id: \.self) { Text($0.title) }
            }
            .pickerStyle(.segmented)
            .listFilter()
            .id(TabListAnchor.start)
            ForEach(rows.items) { event in
                NavigationLink(value: SocialRoute.event(event.id)) {
                    VStack(alignment: .leading, spacing: 6) {
                        EmojiText(event.settings.title).font(.headline)
                        EventDates(dates: event.dates, zone: event.settings.zone, state: event.state)
                        RunsText(runs: event.organizer.displayName, textStyle: .subheadline)
                        if event.invited { Label("Invited", systemImage: "envelope") }
                        if let answer = event.answer { Text(answer.label).foregroundStyle(.secondary) }
                    }
                    .padding(.vertical, 6)
                }
                .keepsRow(event.id)
            }
            PageFooter(rows: rows, empty: scope.empty, symbol: "calendar", place: .below, load: load)
        }
        .listStyle(.plain)
        .scrollOnTabReselection(to: TabListAnchor.start)
        .keepsPlace(in: stored.name, rows: rows.items.map(\.id), loaded: rows.pages > 0, pages: rows.pages)
        .task {
            await rows.show(stored, of: feeds, pages: kept.place(in: stored.name)?.pages)
            await load(false)
        }
        .refreshable { await load(false) }
    }

    private func load(_ more: Bool) async {
        if !more { asked = .now }
        await rows.load(more: more) {
            try await client.events(
                organizer: scope == .organizing ? reader : nil, ended: scope == .past, cursor: $0)
        }
        guard rows.error == nil, !Task.isCancelled, let feeds else { return }
        await rows.save(stored, to: feeds)
        try? await feeds.save(
            rows.items.map { SocialRecord(id: $0.id, value: $0) }, as: .event, replacing: false,
            unlessSavedSince: asked)
    }
}

/// The end of a paged list: the next page comes by itself, a failure waits for Try Again. A list without rows says why
/// in their place.
struct PageFooter<Item: Identifiable & Sendable>: View {
    let rows: PagedRows<Item>
    let empty: LocalizedStringKey
    let symbol: String
    var message: LocalizedStringKey?
    var place = ListStatePlace.whole
    /// Whether the screen shows no row, when it hides some of those it has.
    var isEmpty: Bool?
    let load: (Bool) async -> Void

    var body: some View {
        if let error = rows.error, rows.items.isEmpty, rows.cursor == nil {
            FailureView(message: error) { await load(false) }.listState(place)
        } else if rows.items.isEmpty, rows.pages == 0, rows.error == nil {
            ProgressView().listState(place)
        } else if rows.error != nil || rows.cursor != nil || rows.pages == 0 {
            OlderPages(
                hasOlder: rows.cursor != nil, loading: rows.loading || rows.pages == 0, failure: rows.error,
                page: rows.cursor
            ) {
                await load(rows.error == nil || rows.retryMore)
            }
        } else if isEmpty ?? rows.items.isEmpty {
            EmptyList(title: empty, symbol: symbol, message: message, place: place)
        }
    }
}

extension SignedInAccount {
    /// Whether it may host the voice room of an event.
    var hostsVoice: Bool { startsVoiceRooms != false && navigation?.voiceEnabled != false }
}

struct EventDates: View {
    @Environment(\.timeZone) private var viewerZone
    let dates: EventTime
    let zone: String
    var state: EventState = .scheduled

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            if state == .canceled { Label("Canceled", systemImage: "xmark.circle").foregroundStyle(.red) }
            if state == .unscheduled {
                Label("Date Poll Open", systemImage: "calendar.badge.clock")
            } else {
                dateLine
                if let location = TimeZone(identifier: zone),
                    let name = location.nameWhenForeign(device: viewerZone)
                {
                    EmojiText(name).font(.caption).foregroundStyle(.secondary)
                    dateLine.environment(\.timeZone, location).foregroundStyle(.secondary)
                }
            }
        }
    }

    private var dateLine: some View {
        Text(
            "\(dates.start, format: .dateTime.year().month().day().hour().minute()) – \(dates.end, format: .dateTime.month().day().hour().minute())"
        )
        .font(.subheadline)
    }
}

extension EventAnswer {
    var label: LocalizedStringKey {
        switch self {
        case .going: "Going"
        case .maybe: "Maybe"
        case .declined: "Declined"
        }
    }
}

extension EventVote {
    var label: LocalizedStringKey {
        switch self {
        case .yes: "Yes"
        case .maybe: "Maybe"
        case .no: "No"
        }
    }
}

extension EventPlace.Kind {
    var label: LocalizedStringKey {
        switch self {
        case .physical: "In Person"
        case .url: "Online"
        case .voice: "Voice Room"
        }
    }
}

extension EventAudience {
    var label: LocalizedStringKey {
        switch self {
        case .public: "Everyone on This Server"
        case .followers: "Followers"
        case .following: "Following"
        case .mutuals: "Mutuals"
        case .invited: "Invited Only"
        }
    }
}

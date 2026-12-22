import Domain
import SwiftUI

struct OpenVoiceRoom {
    let open: (String) -> Void
}

extension EnvironmentValues {
    @Entry var openVoiceRoom: OpenVoiceRoom?
}

/// The lists of rooms. What they show belongs to the chosen list and hashtag, so choosing another one empties them.
@Observable
final class VoiceLobby {
    struct Query: Hashable {
        var history = false
        var tag = ""
    }

    let service: any VoiceService
    let rows = PagedRows<RoomEntry>()
    private(set) var query = Query()

    init(service: any VoiceService) { self.service = service }

    func choose(_ query: Query) {
        guard query != self.query else { return }
        self.query = query
        rows.reset()
    }

    /// A read of the first page keeps the length of the list, so that coming back to it does not cut it.
    func load(more: Bool = false) async {
        let query = query
        await rows.load(more: more, keepingLength: true) { [service] cursor in
            try await service.rooms(history: query.history, tag: query.tag, cursor: cursor)
        }
    }
}

/// The destination of voice chat: the call of this account, or the rooms it can join.
struct VoiceRoomsScreen: View {
    let session: ReaderSession
    let account: SignedInAccount

    @State private var lobby: VoiceLobby?
    @State private var starting: VoiceModel?

    private var service: (any VoiceService)? {
        guard session.makeVoiceMedia != nil else { return nil }
        return (session.accountManager as? any VoiceAccounts)?.voiceService(for: account)
    }

    var body: some View {
        Group {
            if let call = session.voiceCalls.current, call.join != nil, call.account.id == account.id {
                VoiceRoomContent(model: call, session: session)
            } else if let lobby {
                VoiceRoomList(lobby: lobby, session: session, account: account, start: start)
            } else {
                ContentUnavailableView("Voice Chat Unavailable", systemImage: "headphones")
            }
        }
        .sheet(item: $starting) { model in RoomEditor(model: model, initial: nil) }
        .onAppear { if lobby == nil { lobby = service.map(VoiceLobby.init) } }
    }

    private func start() {
        guard let service, let factory = session.makeVoiceMedia else { return }
        starting = VoiceModel(service: service, account: account, calls: session.voiceCalls, factory: factory)
    }
}

extension VoiceModel: Identifiable {}

private struct VoiceRoomList: View {
    let lobby: VoiceLobby
    let session: ReaderSession
    let account: SignedInAccount
    let start: () -> Void
    @State private var tag = ""
    @Environment(\.openVoiceRoom) private var open

    private var history: Binding<Bool> {
        Binding(
            get: { lobby.query.history },
            set: { lobby.choose(.init(history: $0, tag: $0 ? "" : tag.trimmingCharacters(in: .whitespaces))) })
    }

    var body: some View {
        List {
            Section {
                Picker("Rooms", selection: history) {
                    Text("Open Rooms").tag(false)
                    Text("History").tag(true)
                }
                .pickerStyle(.segmented)
                .listRowSeparator(.hidden)
                .id(TabListAnchor.start)
                if !lobby.query.history { tagField }
            }
            if let ended = session.voiceCalls.interrupted, ended.accountID == account.id {
                EndedCallRow(call: ended, dismiss: session.voiceCalls.dismissInterrupted)
            }
            Section {
                ForEach(lobby.rows.items) { entry in
                    if entry.open {
                        NavigationLink(value: SocialRoute.voice(entry.id)) { RoomRow(entry: entry) }
                    } else {
                        RoomRow(entry: entry)
                    }
                }
                footer
            }
        }
        .listStyle(.plain)
        .scrollOnTabReselection(to: TabListAnchor.start)
        .navigationTitle("Voice Chat")
        .toolbar {
            if account.startsVoiceRooms != false {
                ToolbarItem(placement: .primaryAction) {
                    Button("Start a Room", systemImage: "plus", action: start)
                        .disabled(session.voiceCalls.current != nil)
                }
            }
        }
        .task(id: lobby.query) { await lobby.load() }
        .refreshable { await lobby.load() }
        .onAppear { tag = lobby.query.tag }
    }

    private var tagField: some View {
        HStack {
            Image(systemName: "number").foregroundStyle(.secondary).accessibilityHidden(true)
            TextField("Hashtag", text: $tag)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .onSubmit { lobby.choose(.init(tag: tag.trimmingCharacters(in: .whitespaces))) }
            if !tag.isEmpty {
                Button("Clear", systemImage: "xmark.circle.fill") {
                    tag = ""
                    lobby.choose(.init())
                }
                .labelStyle(.iconOnly)
                .buttonStyle(.borderless)
                .foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder private var footer: some View {
        if lobby.rows.items.isEmpty, lobby.rows.pages > 0, lobby.rows.error == nil, lobby.rows.cursor == nil {
            ContentUnavailableView {
                Label(emptyTitle, systemImage: "headphones")
            } description: {
                if !lobby.query.history, lobby.query.tag.isEmpty, account.startsVoiceRooms != false {
                    Text("Start a room to talk with others.")
                }
            }
            .listRowSeparator(.hidden)
        } else {
            PageFooter(rows: lobby.rows, empty: "No Rooms") { more in await lobby.load(more: more) }
        }
    }

    private var emptyTitle: LocalizedStringKey {
        if lobby.query.history { return "You have not hosted a room yet." }
        return lobby.query.tag.isEmpty ? "No Rooms" : "No rooms with this hashtag."
    }
}

/// Tells that a call ended by itself, and how to go back to its room.
struct EndedCallRow: View {
    let call: EndedCall
    let dismiss: () -> Void
    @Environment(\.openVoiceRoom) private var open

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            CallEndLabel(end: call.end)
            Text(verbatim: call.room.options.name).foregroundStyle(.secondary)
            HStack {
                if call.end != .closed(.ended) {
                    Button("Open Room") {
                        dismiss()
                        open?.open(call.room.id)
                    }
                }
                Button("Dismiss", action: dismiss)
            }
            .buttonStyle(.bordered)
        }
        .padding(.vertical, 4)
    }
}

struct CallEndLabel: View {
    let end: VoiceCallEnd

    var body: some View {
        switch end {
        case .left: EmptyView()
        case .closed(.ended): Label("The voice chat has ended.", systemImage: "phone.down").font(.headline)
        case .closed(.removed): Label("You are no longer in the room.", systemImage: "phone.down").font(.headline)
        case .closed(.replaced):
            Label("You joined this room on another device.", systemImage: "iphone.and.arrow.forward").font(.headline)
        case .lost(let reason):
            VStack(alignment: .leading, spacing: 4) {
                Label("Connection Lost", systemImage: "wifi.exclamationmark").font(.headline)
                Text(verbatim: reason).font(.subheadline).foregroundStyle(.secondary)
            }
        }
    }
}

private struct RoomRow: View {
    let entry: RoomEntry
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 44

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if let host = entry.host { Avatar(url: host.avatar).frame(width: size, height: size) }
            VStack(alignment: .leading, spacing: 4) {
                RunsText(runs: entry.title, textStyle: .headline)
                if let host = entry.host { RunsText(runs: host.displayName, textStyle: .subheadline) }
                if !entry.description.isEmpty {
                    Text(verbatim: entry.description).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
                }
                if !entry.hashtags.isEmpty {
                    Text(verbatim: entry.hashtags.map { "#" + $0 }.joined(separator: " "))
                        .font(.footnote).foregroundStyle(.tint).lineLimit(1)
                }
                if let count = entry.count {
                    PeopleCount(count: count, capacity: entry.capacity)
                        .font(.footnote).foregroundStyle(.secondary)
                } else {
                    past
                }
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    /// The host sees one's own rooms in the history, so it names their times instead.
    @ViewBuilder private var past: some View {
        if let opened = entry.openedAt {
            Text("Opened \(opened, format: .dateTime.year().month().day().hour().minute())")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        if let ended = entry.endedAt {
            Text("Ended \(ended, format: .dateTime.year().month().day().hour().minute())")
                .font(.subheadline).foregroundStyle(.secondary)
            Text(VoiceLabels.ending(entry.endReason)).font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct PeopleCount: View {
    let count: Int
    let capacity: Int?

    var body: some View {
        Label {
            if let capacity { Text("\(count) of \(capacity) people") } else { Text("\(count) people") }
        } icon: {
            Image(systemName: "person.2")
        }
    }
}

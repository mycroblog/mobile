import Domain
import SwiftUI

/// Visiting a room or opening a notification never joins audio automatically.
struct VoiceRoomScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String

    @State private var model: VoiceModel?
    @State private var unavailable = false
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss

    private struct Watch: Hashable {
        let active: Bool
        let calling: Bool
    }

    private var call: VoiceModel? {
        guard let call = session.voiceCalls.current, call.account.id == account.id, call.join?.room.id == id
        else { return nil }
        return call
    }

    var body: some View {
        Group {
            if let shown = call ?? model {
                VoiceRoomContent(model: shown, session: session) {
                    if shown === model { await shown.show(id) }
                }
            } else if unavailable {
                ContentUnavailableView("Voice Chat Unavailable", systemImage: "headphones")
            } else {
                ProgressView()
            }
        }
        .onAppear(perform: prepare)
        // Leaving goes back to the rooms. A call that ended by itself stays here to say so.
        .onChange(of: call == nil) { _, over in
            if over, session.voiceCalls.interrupted == nil { dismiss() }
        }
        // People come and go in a room that one has not joined. During the call the stream tells of them.
        .task(id: Watch(active: scenePhase == .active, calling: call != nil)) {
            guard scenePhase == .active, call == nil, let model else { return }
            repeat {
                await model.show(id)
            } while await pause()
        }
    }

    private func pause() async -> Bool {
        do { try await Task.sleep(for: .seconds(15)) } catch { return false }
        return !Task.isCancelled
    }

    private func prepare() {
        guard model == nil else { return }
        guard let factory = session.makeVoiceMedia,
            let service = (session.accountManager as? any VoiceAccounts)?.voiceService(for: account)
        else {
            unavailable = true
            return
        }
        model = VoiceModel(service: service, account: account, calls: session.voiceCalls, factory: factory)
    }
}

/// A room before the call, during it and after it ended.
struct VoiceRoomContent: View {
    let model: VoiceModel
    let session: ReaderSession
    var refresh: () async -> Void = {}

    @State private var editing = false
    @State private var inviting = false
    @State private var ending = false
    @State private var moving: String?
    @State private var reporting = false
    @State private var person: RoomMember?
    @Environment(\.openSocial) private var openSocial

    private var me: RoomMember? { model.room?.people.first { $0.id == model.account.accountID } }
    private var interrupted: EndedCall? {
        guard model.join == nil, let ended = session.voiceCalls.interrupted, ended.accountID == model.account.id,
            ended.room.id == model.room?.id ?? model.summary?.id
        else { return nil }
        return ended
    }

    var body: some View {
        content
            .navigationTitle("Voice Chat")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { actions }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if model.join != nil { VoiceControls(model: model, me: me, ending: $ending) }
            }
            .task(id: model.join?.session) {
                guard model.join != nil else { return }
                await model.emoji.load(from: model.service)
            }
            .sheet(isPresented: $editing) { RoomEditor(model: model, initial: model.room?.options) }
            .sheet(isPresented: $inviting) { RoomInvitations(model: model, session: session) }
            .sheet(item: $person) { person in ParticipantSheet(model: model, opened: person) }
            .sheet(isPresented: $reporting) {
                if let room = model.room, let social = session.social(in: model.account.context) {
                    ReportScreen(
                        model: social,
                        target: .voice(host: room.host.id, id: room.id, title: room.options.name))
                }
            }
            .confirmationDialog(
                "Leave the current room and join this one muted?",
                isPresented: Binding(get: { moving != nil }, set: { if !$0 { moving = nil } }),
                titleVisibility: .visible, presenting: moving
            ) { previous in
                Button("Move Here") {
                    guard let id = model.room?.id else { return }
                    model.run { try await model.move(from: previous, to: id) }
                }
            }
            .confirmationDialog("End the room for everyone?", isPresented: $ending, titleVisibility: .visible) {
                Button("End Room", role: .destructive) { model.perform(.end) }
            }
    }

    @ViewBuilder private var content: some View {
        if let room = model.room {
            List {
                if let interrupted { ended(interrupted.end) }
                if let failure = model.failure {
                    Label {
                        Text(verbatim: failure)
                    } icon: {
                        Image(systemName: "exclamationmark.triangle")
                    }
                    .foregroundStyle(.red)
                }
                header(room)
                if model.join == nil { joining(room) }
                people(room)
            }
            .refreshable { await refresh() }
        } else if let summary = model.summary {
            closed(summary)
        } else if let failure = model.failure {
            FailureView(message: failure, retry: refresh)
        } else {
            ProgressView()
        }
    }

    private func ended(_ end: VoiceCallEnd) -> some View {
        Section {
            CallEndLabel(end: end)
            Button("Dismiss") { session.voiceCalls.dismissInterrupted() }
        }
    }

    private func header(_ room: RoomInfo) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                RunsText(runs: room.title, textStyle: .title2).bold().accessibilityAddTraits(.isHeader)
                if !room.options.description.isEmpty {
                    Text(verbatim: room.options.description).textSelection(.enabled)
                }
                PeopleCount(count: room.count, capacity: room.options.capacity)
                    .font(.subheadline).foregroundStyle(.secondary)
                Label(VoiceLabels.audience(room.options.visibility), systemImage: "eye")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            .id(TabListAnchor.start)
            ForEach(room.options.tags.split(separator: " ").map(String.init), id: \.self) { tag in
                Button("#" + tag) { openSocial?.open(.hashtag(tag)) }
            }
        }
    }

    @ViewBuilder private func joining(_ room: RoomInfo) -> some View {
        Section {
            if let active = session.voiceCalls.current {
                if active === model {
                    ProgressView("Joining…").frame(maxWidth: .infinity)
                } else if active.account.id == model.account.id, let previous = active.movableSession {
                    Button("Move Here", systemImage: "headphones") { moving = previous }
                } else {
                    Text("Leave your current room before joining another.").foregroundStyle(.secondary)
                }
            } else {
                Button {
                    model.run { try await model.enter { try await model.service.joinRoom(room.id) } }
                } label: {
                    Label("Join with Microphone Off", systemImage: "headphones").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .disabled(model.busy)
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
            }
        }
    }

    @ViewBuilder private func people(_ room: RoomInfo) -> some View {
        let speakers = room.people.filter { $0.speaker }
        let listeners = room.people.filter { !$0.speaker }
        Section("Speakers") {
            SpeakerGrid(speakers: speakers, model: model) { person = $0 }
        }
        if !listeners.isEmpty {
            Section("Listeners") {
                ForEach(listeners) { member in
                    Button {
                        person = member
                    } label: {
                        ListenerRow(member: member, model: model)
                    }
                    .buttonStyle(.plain)
                    .menuRowSeparator()
                }
            }
        }
    }

    private func closed(_ summary: RoomEntry) -> some View {
        ContentUnavailableView {
            Label {
                if summary.name.isEmpty { Text("Voice Room") } else { RunsText(runs: summary.title) }
            } icon: {
                Image(systemName: summary.open ? "lock" : "phone.down")
            }
        } description: {
            if summary.open {
                Text("This room is open but unavailable to this account.")
            } else {
                Text("This room has ended.")
            }
            if !summary.description.isEmpty { Text(verbatim: summary.description) }
        }
    }

    @ToolbarContentBuilder private var actions: some ToolbarContent {
        ToolbarItem(placement: .primaryAction) {
            if let room = model.room {
                Menu("More", systemImage: "ellipsis") {
                    if model.join != nil, me?.host == true || me?.cohost == true {
                        Button("Invitations", systemImage: "envelope") { inviting = true }
                    }
                    if model.join != nil, me?.host == true {
                        Button("Edit Room", systemImage: "pencil") { editing = true }
                    } else if model.connected, me?.speaker == true {
                        Button("Listen Only", systemImage: "headphones") { model.perform(.listen) }
                    }
                    if room.host.id != model.account.accountID, me?.cohost != true {
                        Button("Report Voice Room", systemImage: "flag") { reporting = true }
                    }
                    if model.join != nil, me?.host == true {
                        Button("End Room", systemImage: "phone.down", role: .destructive) { ending = true }
                    }
                }
            }
        }
    }
}

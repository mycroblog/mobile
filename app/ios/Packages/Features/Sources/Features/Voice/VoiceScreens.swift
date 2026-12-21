import AVFAudio
import Domain
import SwiftUI

struct OpenVoiceRoom {
    let open: (String) -> Void
}

extension EnvironmentValues {
    @Entry var openVoiceRoom: OpenVoiceRoom?
}

struct VoiceRoomsScreen: View {
    let session: ReaderSession
    let account: SignedInAccount

    var body: some View {
        VoiceRoomScreen(session: session, account: account, id: nil)
    }
}

/// Visiting a room or opening a notification never joins audio automatically.
struct VoiceRoomScreen: View {
    let session: ReaderSession
    let account: SignedInAccount
    let id: String?

    @State private var model: VoiceModel?

    var body: some View {
        Group {
            if let call = session.voiceCalls.current {
                if call.account.id != account.id {
                    ContentUnavailableView("Another Account Is in a Call", systemImage: "phone")
                } else if call.join == nil {
                    ProgressView("Joining…")
                } else if let model, id != call.room?.id, model !== call {
                    VoiceContent(model: model, session: session, id: id)
                } else {
                    VoiceContent(model: call, session: session, id: call.room?.id)
                }
            } else if let model {
                VoiceContent(model: model, session: session, id: id)
            } else {
                ContentUnavailableView("Voice Chat Unavailable", systemImage: "headphones")
            }
        }
        .task(id: account.id) {
            guard let factory = session.makeVoiceMedia,
                let api = (session.accountManager as? any VoiceAccounts)?.voiceService(for: account)
            else { return }
            if let call = session.voiceCalls.current, call.account.id == account.id, let id, call.room?.id == id {
                model = call
                return
            }
            let value = VoiceModel(service: api, account: account, calls: session.voiceCalls, factory: factory)
            model = value
            if let id {
                value.show(id)
            } else {
                value.load(history: false, tag: "")
            }
        }
    }
}

private struct VoiceContent: View {
    let model: VoiceModel
    let session: ReaderSession
    let id: String?
    private func reasonLabel(_ reason: String?) -> LocalizedStringKey {
        switch reason {
        case "host": "Closed by the host"
        case "empty": "Everyone left"
        case "host_disconnected": "Host lost connection"
        case "host_ineligible": "Host access revoked"
        case "moderator": "Closed by a moderator"
        case "time_limit": "Duration limit reached"
        case "disabled": "Voice chat disabled"
        case "host_absent": "Host did not arrive"
        case "unattended": "No participants joined"
        default: "Room closed"
        }
    }

    @Environment(\.openVoiceRoom) private var open
    @State private var history = false
    @State private var tag = ""
    @State private var editing = false
    @State private var reacting = false
    @State private var invitations = false
    @State private var ending = false
    @State private var denied = false
    @State private var moving: String?
    @State private var removing: RoomMember?
    @State private var transferring: RoomMember?
    @State private var transferAndLeave = false

    var body: some View {
        List {
            if let active = session.voiceCalls.current, active !== model, let current = active.room {
                Button("Return to Active Room", systemImage: "phone.fill") { open?.open(current.id) }
                    .menuRowSeparator()
            }
            if let failure = model.failure { Text(verbatim: failure).foregroundStyle(.red) }
            if model.busy { ProgressView() }
            if model.disconnected {
                ContentUnavailableView("Disconnected", systemImage: "phone.down")
                Button("Refresh") {
                    model.disconnected = false
                    if let id {
                        model.show(id)
                    } else {
                        model.room = nil
                        model.load(history: history, tag: tag)
                    }
                }
            } else if let room = model.room {
                controls(room)
                Section("Participants") {
                    ForEach(room.people) { person in
                        participant(person, in: room)
                    }
                }
            } else if id == nil {
                lobby
            } else if !model.busy {
                if let summary = model.summary {
                    if summary.available {
                        Text("This room is open but unavailable to this account.")
                    } else {
                        Text("This room has ended.")
                    }
                    if !summary.title.isEmpty { Text(summary.title) }
                    if !summary.subtitle.isEmpty { Text(summary.subtitle) }
                }
                Button("Retry") {
                    if let id { model.show(id) }
                }
            }
        }
        .scrollOnTabReselection(to: TabListAnchor.start)
        .navigationTitle(model.room?.options.name ?? String(localized: "Voice Chat"))
        .task(id: model.join?.session) {
            guard model.join != nil else { return }
            await model.emoji.load(from: model.service)
        }
        .sheet(isPresented: $editing) {
            RoomEditor(model: model, initial: model.room?.options)
        }
        .sheet(isPresented: $invitations) {
            RoomInvitations(model: model, session: session)
        }
        .confirmationDialog(
            "Leave the current room and join this one muted?",
            isPresented: Binding(get: { moving != nil }, set: { if !$0 { moving = nil } }),
            titleVisibility: .visible, presenting: moving
        ) { previous in
            Button("Move Here") {
                if let id { model.run { try await model.move(from: previous, to: id) } }
            }
        }
        .confirmationDialog(
            "Remove participant permanently?",
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            titleVisibility: .visible, presenting: removing
        ) { person in
            Button("Remove Participant", role: .destructive) { model.perform(.remove(person.id)) }
        } message: { person in
            Text("\(person.handle) will no longer be able to see or join this room.")
        }
        .confirmationDialog(
            "Transfer host privileges?",
            isPresented: Binding(get: { transferring != nil }, set: { if !$0 { transferring = nil } }),
            titleVisibility: .visible, presenting: transferring
        ) { person in
            if transferAndLeave {
                Button("Transfer and Leave", role: .destructive) { model.leave(next: person.id) }
            } else {
                Button("Transfer Host") { model.perform(.handover(person.id)) }
            }
        } message: { person in
            Text("\(person.handle) will control the room settings and can end the call.")
        }
        .confirmationDialog("End the room for everyone?", isPresented: $ending, titleVisibility: .visible) {
            Button("End Room", role: .destructive) { model.perform(.end) }
        }
    }

    @ViewBuilder private var lobby: some View {
        Section {
            Button("Start a Room", systemImage: "plus") { editing = true }
                .menuRowSeparator()
                .disabled(session.voiceCalls.current != nil)
                .id(TabListAnchor.start)
            Picker("Rooms", selection: $history) {
                Text("Open Rooms").tag(false)
                Text("History").tag(true)
            }
            .pickerStyle(.segmented)
            .disabled(model.busy)
            .onChange(of: history) { _, value in model.load(history: value, tag: tag) }
            if !history {
                TextField("Hashtag", text: $tag)
                    .textInputAutocapitalization(.never)
                    .onSubmit { model.load(history: false, tag: tag) }
            }
            Button("Refresh") { model.load(history: history, tag: tag) }
        }
        Section {
            if model.page.entries.isEmpty && !model.busy {
                ContentUnavailableView("No Rooms", systemImage: "headphones")
            }
            ForEach(model.page.entries) { entry in
                Button {
                    open?.open(entry.id)
                } label: {
                    VStack(alignment: .leading) {
                        Text(verbatim: entry.title)
                        if let start = entry.openedAt {
                            Text("Opened \(start, format: .dateTime.year().month().day().hour().minute())").font(
                                .subheadline)
                        } else {
                            Text(verbatim: entry.subtitle).font(.subheadline).foregroundStyle(.secondary)
                        }
                        if let end = entry.endedAt {
                            Text("Ended \(end, format: .dateTime.year().month().day().hour().minute())").font(
                                .subheadline)
                            Text(reasonLabel(entry.endReason)).font(.caption)
                        }
                    }
                }.disabled(!entry.available)
            }
            if model.page.cursor != nil {
                Button("More") { model.load(history: history, tag: tag, more: true) }
            }
        }
    }

    @ViewBuilder private func controls(_ room: RoomInfo) -> some View {
        let me = room.people.first { $0.id == model.account.accountID }
        Section {
            Text(
                verbatim: [room.options.icon, room.host, room.options.visibility].filter { !$0.isEmpty }.joined(
                    separator: " · ")
            )
            .id(TabListAnchor.start)
            if !room.options.description.isEmpty { Text(verbatim: room.options.description) }
            if me?.cohost != true, let host = room.hostID, let social = session.social(in: model.account.context) {
                ReportButton(model: social, target: .voice(host: host, id: room.id, title: room.options.name))
                    .menuRowSeparator()
            }
            if !room.options.tags.isEmpty { Text(verbatim: room.options.tags) }
            LabeledContent("Participants", value: "\(room.count)/\(room.options.capacity ?? room.count)")
            if model.join == nil {
                if let active = session.voiceCalls.current {
                    if let previous = active.movableSession {
                        Button("Move Here", systemImage: "headphones") { moving = previous }
                            .menuRowSeparator()
                    } else {
                        Text("Leave your current room before joining another.")
                    }
                } else {
                    Button("Join with Microphone Off", systemImage: "headphones") {
                        model.run { try await model.enter { try await model.service.joinRoom(room.id) } }
                    }
                    .menuRowSeparator()
                }
            } else {
                if !model.connected {
                    ProgressView("Connecting…")
                } else if me?.speaker == true {
                    Button {
                        if model.mic {
                            model.microphone(false)
                        } else {
                            let joining = model.join?.session
                            Task {
                                let allowed = await AVAudioApplication.requestRecordPermission()
                                guard model.join?.session == joining else { return }
                                denied = !allowed
                                if allowed { model.microphone(true) }
                            }
                        }
                    } label: {
                        if model.mic {
                            Label("Mute", systemImage: "mic.slash")
                        } else {
                            Label("Turn On Microphone", systemImage: "mic")
                        }
                    }
                    .menuRowSeparator()
                    if denied { Text("Allow microphone access to speak. You can still listen.") }
                    if me?.host != true {
                        Button("Listen Only") { model.perform(.listen) }
                    }
                } else if room.canSpeak {
                    Button("Become a Speaker") { model.perform(.speak) }
                } else if me?.hand == true {
                    Button("Lower Hand") { model.perform(.lowerHand) }
                } else {
                    Button("Raise Hand", systemImage: "hand.raised") { model.perform(.raiseHand) }
                        .menuRowSeparator()
                }
                if model.connected, let joined = model.join {
                    Button("React", systemImage: "face.smiling") { reacting = true }
                        .menuRowSeparator()
                        .sheet(isPresented: $reacting) {
                            EmojiPicker(client: model.service, sharedCatalog: model.emoji, forReaction: true) { code in
                                guard model.connected, model.join?.session == joined.session else { return }
                                model.perform(.react(code))
                            }
                            .presentationDetents([.medium, .large])
                        }
                }
                if me?.host != true || room.count == 1 {
                    Button("Leave", role: .destructive) { model.leave() }
                }
            }
        }
        .disabled(model.busy && !model.mic)
        if me?.host == true || me?.cohost == true {
            Section {
                Button("Invitations") { invitations = true }
                if me?.host == true {
                    Button("Edit Room") { editing = true }
                    Button("End Room", role: .destructive) { ending = true }
                }
            }
        }
    }

    @ViewBuilder private func participant(_ person: RoomMember, in room: RoomInfo) -> some View {
        let me = room.people.first { $0.id == model.account.accountID }
        HStack {
            VStack(alignment: .leading) {
                Text(verbatim: person.handle)
                Group {
                    if person.host {
                        Text("Host")
                    } else if person.cohost {
                        Text("Co-host")
                    } else if person.speaker {
                        Text("Speaker")
                    } else {
                        Text("Listener")
                    }
                }.font(.caption)
            }
            Spacer()
            if person.hand { Image(systemName: "hand.raised").accessibilityLabel("Hand raised") }
            if model.speaking.contains(person.id) { Image(systemName: "mic").accessibilityLabel("Microphone on") }
            if let code = model.reactions[person.id] {
                if let emoji = model.emoji[code] {
                    RunsText(runs: [ContentRun(content: .emoji(emoji))], textStyle: .title)
                        .lineLimit(1).frame(maxWidth: 96)
                } else {
                    Text(verbatim: code).font(code.hasPrefix(":") ? .footnote : .title)
                        .lineLimit(1).frame(maxWidth: 112)
                }
            }
            if person.id != model.account.accountID && !person.host && (me?.host == true || me?.cohost == true) {
                Menu {
                    if person.hand { Button("Dismiss Hand") { model.perform(.dismissHand(person.id)) } }
                    if person.speaker { Button("Mute") { model.perform(.mute(person.id)) } }
                    Button("Allow Speaking") { model.perform(.grant(person.id)) }
                    Button("Revoke Speaking") { model.perform(.revoke(person.id)) }
                    if me?.host == true {
                        if person.cohost {
                            Button("Remove Co-host") { model.perform(.demote(person.id)) }
                        } else {
                            Button("Make Co-host") { model.perform(.promote(person.id)) }
                        }
                        Button("Transfer Host") {
                            transferAndLeave = false
                            transferring = person
                        }
                        Button("Transfer and Leave") {
                            transferAndLeave = true
                            transferring = person
                        }
                    }
                    Button("Remove Participant", role: .destructive) { removing = person }
                } label: {
                    Label("Manage Participant", systemImage: "ellipsis.circle").labelStyle(.iconOnly)
                }
            }
        }
    }
}

private struct RoomInvitations: View {
    let model: VoiceModel
    let session: ReaderSession
    @State private var query = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if let failure = model.failure { Text(verbatim: failure).foregroundStyle(.red) }
                if model.busy { ProgressView() }
                Section("Find an Account") {
                    TextField("Account", text: $query).textInputAutocapitalization(.never)
                    Button("Search") {
                        guard let client = session.social(in: model.account.context)?.client else { return }
                        model.run {
                            let accounts = try await client.page(.accounts(query), cursor: nil)
                            model.people = accounts.entries.compactMap {
                                if case .account(let user) = $0 { user } else { nil }
                            }
                        }
                    }.disabled(query.isEmpty)
                    ForEach(
                        model.people.filter {
                            $0.id != model.account.accountID && $0.handle?.dropFirst().contains("@") == false
                        }
                    ) { user in
                        Menu(user.handle ?? user.id) {
                            Button("Invite Listener") { model.perform(.invite(user.id, speaker: false)) }
                            Button("Invite Speaker") { model.perform(.invite(user.id, speaker: true)) }
                        }
                    }
                }
                Section("Invited") {
                    ForEach(model.invites.entries) { user in
                        LabeledContent(user.title, value: user.subtitle)
                            .swipeActions { Button("Revoke", role: .destructive) { model.perform(.uninvite(user.id)) } }
                    }
                    if model.invites.cursor != nil { Button("More") { model.loadInvites(more: true) } }
                }
            }
            .navigationTitle("Invitations")
            .toolbar { Button("Done") { dismiss() } }
            .task { model.loadInvites() }
        }
    }
}

private struct RoomEditor: View {
    let model: VoiceModel
    @State private var options: RoomOptions
    @Environment(\.dismiss) private var dismiss

    private var withinLimits: Bool {
        options.name.unicodeScalars.count <= 100 && options.description.unicodeScalars.count <= 500
            && options.tags.split { $0 == "," || $0.isWhitespace }.count <= 5
    }

    init(model: VoiceModel, initial: RoomOptions?) {
        self.model = model
        _options = State(initialValue: initial ?? RoomOptions())
    }

    var body: some View {
        NavigationStack {
            Form {
                if let failure = model.failure { Text(verbatim: failure).foregroundStyle(.red) }
                TextField("Name", text: $options.name)
                    .onChange(of: options.name) { old, new in if options.post == old { options.post = new } }
                TextField("Emoji", text: $options.icon)
                TextField("Description", text: $options.description, axis: .vertical)
                TextField("Hashtags", text: $options.tags)
                if !withinLimits {
                    Text("Use up to 100 characters for the name, 500 for the description and five hashtags.")
                        .foregroundStyle(.red)
                }
                TextField("Maximum participants", value: $options.capacity, format: .number).keyboardType(.numberPad)
                Picker("Who Can Join", selection: $options.visibility) {
                    Text("Local").tag("local")
                    Text("Followers").tag("followers")
                    Text("Following").tag("following")
                    Text("Mutuals").tag("mutuals")
                    Text("Invited").tag("invited")
                }
                Picker("Who Can Speak", selection: $options.speakers) {
                    Text("Everyone").tag("everyone")
                    Text("Followers").tag("followers")
                    Text("Following").tag("following")
                    Text("Mutuals").tag("mutuals")
                    Text("Manual").tag("manual")
                }
                if model.room == nil && options.allowsPost {
                    Toggle(
                        "Publish a post with the room link",
                        isOn: Binding(
                            get: { options.post != nil }, set: { options.post = $0 ? options.name : nil }
                        ))
                    if options.post != nil {
                        TextField(
                            "Opening Post",
                            text: Binding(
                                get: { options.post ?? "" }, set: { options.post = $0 }
                            ), axis: .vertical)
                        TextField("Language (optional)", text: $options.postLanguage)
                            .autocorrectionDisabled().textInputAutocapitalization(.never)
                        if options.visibility == "followers" {
                            Text("Only followers will see this post.").font(.footnote)
                        } else {
                            Text("The post stays on this server.").font(.footnote)
                        }
                    }
                }
            }
            .navigationTitle(model.room == nil ? "Start a Room" : "Edit Room")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        model.run {
                            if let room = model.room {
                                model.room = try await model.service.editRoom(room.id, options: options)
                            } else {
                                try await model.enter { try await model.service.startRoom(options) }
                            }
                            dismiss()
                        }
                    }.disabled(
                        model.busy || !withinLimits
                            || options.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            || (options.capacity ?? 2) < 2)
                }
            }
            .interactiveDismissDisabled(model.busy)
        }
    }
}

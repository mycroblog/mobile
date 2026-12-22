import Domain
import SwiftUI

/// The settings of a new room, or of the one that runs when `initial` holds them.
struct RoomEditor: View {
    let model: VoiceModel
    private let original: RoomOptions
    private let creating: Bool
    @State private var options: RoomOptions
    @State private var asking = false
    @State private var choosingIcon = false
    @Environment(\.dismiss) private var dismiss

    init(model: VoiceModel, initial: RoomOptions?) {
        self.model = model
        creating = initial == nil
        original = initial ?? RoomOptions()
        _options = State(initialValue: original)
    }

    private var changed: Bool { options != original }
    private var nameFits: Bool { options.name.unicodeScalars.count <= 100 }
    private var descriptionFits: Bool { options.description.unicodeScalars.count <= 500 }
    private var tagsFit: Bool { options.tags.split { $0 == "," || $0.isWhitespace }.count <= 5 }
    private var capacityFits: Bool { (options.capacity ?? 2) >= 2 }
    private var ready: Bool {
        nameFits && descriptionFits && tagsFit && capacityFits
            && !options.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            AlignedForm {
                if let failure = model.failure {
                    Label {
                        Text(verbatim: failure)
                    } icon: {
                        Image(systemName: "exclamationmark.triangle")
                    }
                    .foregroundStyle(.red)
                }
                about
                access
                if creating && options.allowsPost { post }
            }
            .disabled(model.busy)
            .navigationTitle(creating ? "Start a Room" : "Edit Room")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { if changed { asking = true } else { dismiss() } }.disabled(model.busy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if model.busy {
                        ProgressView()
                    } else {
                        Button(creating ? "Start" : "Save", action: save).disabled(!ready || (!creating && !changed))
                    }
                }
            }
            .discardGuard(changed: changed, sending: model.busy, asking: $asking) { dismiss() }
        }
    }

    private var about: some View {
        Section {
            TextField("Name", text: $options.name)
                .onChange(of: options.name) { old, new in if options.post == old { options.post = new } }
            if !nameFits { problem("Use up to 100 characters.") }
            icon
            TextField("Description", text: $options.description, axis: .vertical)
            if !descriptionFits { problem("Use up to 500 characters.") }
            TextField("Hashtags", text: $options.tags)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            if !tagsFit { problem("Use up to five hashtags.") }
        }
    }

    private var icon: some View {
        HStack {
            Button {
                choosingIcon = true
            } label: {
                LabeledContent {
                    if options.icon.isEmpty {
                        Text("None")
                    } else {
                        EmojiGlyph(code: options.iconCode, catalog: model.emoji)
                    }
                } label: {
                    Text("Emoji").foregroundStyle(Color.primary)
                }
                .contentShape(Rectangle())
            }
            .accessibilityIdentifier("room-icon")
            if !options.icon.isEmpty {
                Button("Remove", systemImage: "xmark.circle.fill") { options.icon = "" }
                    .labelStyle(.iconOnly)
                    .foregroundStyle(.secondary)
            }
        }
        // Two buttons in one row of a form: each reacts on its own only when borderless.
        .buttonStyle(.borderless)
        .task { await model.emoji.load(from: model.service) }
        .sheet(isPresented: $choosingIcon) {
            EmojiPicker(client: model.service, sharedCatalog: model.emoji) { options.choose(icon: $0) }
        }
    }

    private var access: some View {
        Section {
            TextField("Maximum participants", value: $options.capacity, format: .number).keyboardType(.numberPad)
            if !capacityFits { problem("A room holds at least two people.") }
            Picker("Who Can Join", selection: $options.visibility) {
                ForEach(["local", "followers", "following", "mutuals", "invited"], id: \.self) { value in
                    Text(VoiceLabels.audience(value)).tag(value)
                }
            }
            Picker("Who Can Speak", selection: $options.speakers) {
                ForEach(["everyone", "followers", "following", "mutuals", "manual"], id: \.self) { value in
                    Text(VoiceLabels.speakers(value)).tag(value)
                }
            }
        } footer: {
            if options.speakers == "manual" { Text("Listeners raise their hand, and you allow them to speak.") }
        }
    }

    private var post: some View {
        Section {
            Toggle(
                "Publish a post with the room link",
                isOn: Binding(
                    get: { options.post != nil }, set: { options.post = $0 ? options.name : nil }
                ))
            if options.post != nil {
                TextField(
                    "Opening Post",
                    text: Binding(get: { options.post ?? "" }, set: { options.post = $0 }), axis: .vertical)
                LanguagePicker(title: "Language", language: $options.postLanguage, unset: "Automatic")
            }
        } footer: {
            if options.post != nil {
                if options.visibility == "followers" {
                    Text("Only followers will see this post.")
                } else {
                    Text("The post stays on this server.")
                }
            }
        }
    }

    private func problem(_ text: LocalizedStringKey) -> some View {
        Text(text).font(.footnote).foregroundStyle(.red)
    }

    private func save() {
        let options = options
        model.run {
            if creating {
                try await model.enter { try await model.service.startRoom(options) }
            } else {
                try await model.edit(options)
            }
            dismiss()
        }
    }
}

import Domain
import PhotosUI
import SwiftUI

struct EditProfile: View {
    let model: SocialModel
    let profile: AccountProfile
    let original: ProfileDraft
    let saved: (AccountProfile) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var draft: ProfileDraft
    @State private var busy = false
    @State private var discard = false
    @State private var error: String?

    init(model: SocialModel, profile: AccountProfile, original: ProfileDraft, saved: @escaping (AccountProfile) -> Void)
    {
        self.model = model
        self.profile = profile
        self.original = original
        self.saved = saved
        _draft = State(initialValue: original)
    }

    var body: some View {
        NavigationStack {
            Form {
                if let error { Text(verbatim: error).foregroundStyle(.red) }
                Section {
                    ProfilePicture(
                        header: false, url: profile.account.avatar, data: $draft.avatar, busy: $busy, error: $error)
                    ProfilePicture(
                        header: true, url: profile.details.header, data: $draft.header, busy: $busy, error: $error)
                }
                Section {
                    TextField("Display name", text: $draft.name)
                    count(draft.name.unicodeScalars.count, 30)
                    TextField("Bio", text: $draft.bio, axis: .vertical).lineLimit(3...12)
                    count(draft.bio.unicodeScalars.count, 500)
                }
                fields
                preferences
                Section("Author credit domains") {
                    Text("These public domains and their subdomains can credit your handle through fediverse:creator.")
                        .font(.footnote).foregroundStyle(.secondary)
                    TextField("One domain per line", text: $draft.domains, axis: .vertical)
                        .lineLimit(3...12)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    count(draft.websites.count, 100)
                }
            }
            .disabled(busy)
            .navigationTitle("Edit Profile")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        if draft == original { dismiss() } else { discard = true }
                    }
                    .disabled(busy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button("Save", action: save).disabled(draft == original || !draft.valid)
                    }
                }
            }
        }
        .confirmationDialog("Discard profile changes?", isPresented: $discard) {
            Button("Discard", role: .destructive) { dismiss() }
        }
        .interactiveDismissDisabled(busy || draft != original)
    }

    private func count(_ current: Int, _ limit: Int) -> some View {
        Text("\(current) / \(limit)").font(.caption).foregroundStyle(current > limit ? Color.red : Color.secondary)
    }

    private var fields: some View {
        Section("Profile fields") {
            ForEach(draft.fields.indices, id: \.self) { index in
                VStack(alignment: .leading) {
                    TextField("Field name", text: $draft.fields[index].name)
                    count(draft.fields[index].name.unicodeScalars.count, 255)
                    TextField("Field value", text: $draft.fields[index].value)
                    count(draft.fields[index].value.unicodeScalars.count, 255)
                    Button("Remove Field", role: .destructive) { draft.fields.remove(at: index) }
                        .buttonStyle(.borderless)
                }
            }
            if draft.fields.count < 4 {
                Button("Add Field", systemImage: "plus") { draft.fields.append(ProfileFieldInput()) }
            }
        }
    }

    private var preferences: some View {
        Section("Account and discovery") {
            Toggle("Approve follow requests", isOn: $draft.locked)
            Toggle("Automated account", isOn: $draft.bot)
            Toggle("Suggest my account and match partial names in search", isOn: $draft.discoverable)
            Toggle("Allow indexing of my profile and public posts", isOn: $draft.indexable)
            if draft.aiPolicy == "deny" {
                Text("Your server already asks AI tools to avoid training and other uses.")
            } else {
                if draft.aiPolicy == "deny_training" {
                    Text("Your server already opts out of AI training.")
                }
                Toggle("Ask AI tools not to use my pages", isOn: $draft.aiOptOut)
            }
            Toggle(
                "Publish public posts via Atom",
                isOn: Binding(
                    get: { draft.feed ?? draft.indexable }, set: { draft.feed = $0 }
                ))
            if draft.feed == nil {
                Text("Currently follows search indexing. Changing this switch makes the feed independent.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            Picker("Show followers and following to", selection: $draft.follows) {
                Text("Everyone").tag("public")
                Text("Followers").tag("followers")
                Text("Only me").tag("private")
            }
        }
    }

    private func save() {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                saved(try await model.client.editProfile(original, changes: draft))
                dismiss()
                await model.changed(.profile)
            } catch { self.error = socialError(error) }
        }
    }
}

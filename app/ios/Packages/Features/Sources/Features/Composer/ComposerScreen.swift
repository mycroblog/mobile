import Domain
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ComposerScreen: View {
    @Bindable var model: PostComposer
    @Environment(\.dismiss) private var dismiss
    @FocusState private var writing: Bool
    @State private var choosingFile = false
    @State private var picked: PhotosPickerItem?
    @ScaledMetric(relativeTo: .body) private var textHeight: CGFloat = 132

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextEditor(text: $model.draft.text)
                        .frame(minHeight: textHeight)
                        .focused($writing)
                        .accessibilityLabel("Post text")
                        .accessibilityIdentifier("post-text")
                    TextField("Content warning", text: $model.draft.spoilerText, axis: .vertical)
                } header: {
                    HandleText(address: model.account.address)
                        .textCase(nil)
                } footer: {
                    if model.hasUnsavedChanges {
                        Text("Draft not saved. Check the space available on this device.")
                            .foregroundStyle(.red)
                        Button("Retry Save", action: model.save)
                    }
                }
                Section {
                    Picker("Visibility", selection: $model.draft.visibility) {
                        ForEach(model.visibilities, id: \.self) { visibility in
                            Text(visibility.title).tag(visibility)
                        }
                    }
                    TextField("Language", text: $model.draft.language)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } footer: {
                    Text(model.draft.visibility.audience)
                    if model.draft.visibility == .direct {
                        Text("Include each recipient’s @handle in your message.")
                    }
                    Text("Enter a language tag such as en or ja, or leave blank for your account default.")
                    if model.draft.language.count > 35 {
                        Text("Use at most 35 characters for the language tag.").foregroundStyle(.red)
                    }
                }
                media
            }
            .navigationTitle(
                model.draft.isNewMessage
                    ? LocalizedStringKey("New Message") : model.draft.replyTo == nil ? "New Post" : "Reply"
            )
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                        .disabled(model.hasUnsavedChanges || model.isAddingMedia)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Post", action: model.send).disabled(!model.canSend)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .onAppear { writing = true }
            .onChange(of: model.isFinished) { if model.isFinished { dismiss() } }
            .alert("Could Not Complete Action", isPresented: showingError) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(model.errorMessage ?? "")
            }
        }
        .interactiveDismissDisabled(model.hasUnsavedChanges || model.isAddingMedia)
    }

    private var showingError: Binding<Bool> {
        Binding(get: { model.errorMessage != nil }, set: { if !$0 { model.errorMessage = nil } })
    }

    private var media: some View {
        Section("Media") {
            ForEach($model.draft.media) { $attachment in
                VStack(alignment: .leading) {
                    HStack {
                        Text(attachment.name).lineLimit(1).truncationMode(.middle)
                        Spacer()
                        Button("Remove", role: .destructive) {
                            let id = attachment.id
                            model.draft.media.removeAll { $0.id == id }
                        }
                        .buttonStyle(.borderless)
                    }
                    TextField("Media description", text: $attachment.description, axis: .vertical)
                }
            }
            if model.isAddingMedia {
                ProgressView("Adding media…")
            } else if model.draft.media.count < 4 {
                PhotosPicker(
                    selection: $picked, matching: .any(of: [.images, .videos]), preferredItemEncoding: .compatible
                ) {
                    Label("Photos and Videos", systemImage: "photo.on.rectangle")
                }
                Button("Add media", systemImage: "paperclip") { choosingFile = true }
            }
            if !model.draft.media.isEmpty {
                Toggle("Sensitive media", isOn: $model.draft.sensitive)
            }
        }
        .onChange(of: picked) { _, item in
            guard let item else { return }
            picked = nil
            Task {
                await model.addMedia {
                    guard let file = try await item.loadTransferable(type: PickedMedia.self) else {
                        throw CocoaError(.fileReadUnknown)
                    }
                    return try ImportedMedia(url: file.url, temporary: true)
                }
            }
        }
        .fileImporter(isPresented: $choosingFile, allowedContentTypes: [.image, .movie, .audio]) { result in
            Task { @MainActor in
                await model.addMedia { try ImportedMedia(url: result.get(), temporary: false) }
            }
        }
    }
}

extension PostVisibility {
    fileprivate var title: LocalizedStringKey {
        switch self {
        case .public: "Public"
        case .local: "Local"
        case .unlisted: "Unlisted"
        case .private: "Followers"
        case .direct: "Direct"
        }
    }

    fileprivate var audience: LocalizedStringKey {
        switch self {
        case .public: "Anyone can see this post on public timelines."
        case .local: "Visible to people signed in on this server and your followers."
        case .unlisted: "Anyone can see this post. It stays off public timelines."
        case .private: "Visible to followers and people you mention."
        case .direct: "Visible to people you mention."
        }
    }
}

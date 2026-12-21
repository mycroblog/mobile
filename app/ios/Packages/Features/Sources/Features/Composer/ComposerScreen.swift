import Domain
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ComposerScreen: View {
    @Bindable var model: PostComposer
    var client: (any DraftService)?
    @State private var publishAt = Date.now.addingTimeInterval(3600)
    @Environment(\.timeZone) private var timeZone
    @State private var pickingEmoji = false
    @State private var inlineImage: PhotosPickerItem?
    @State private var uploadingImage = false
    @State private var selection: TextSelection?
    @Environment(\.dismiss) private var dismiss
    @FocusState private var writing: Bool
    @State private var choosingFile = false
    @State private var picked: PhotosPickerItem?
    @ScaledMetric(relativeTo: .body) private var textHeight: CGFloat = 132

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if model.draft.missingTarget == true {
                        Text("The original post is unavailable. This will be a separate post.").foregroundStyle(.orange)
                    }
                    if model.draft.needsApproval == true {
                        Label("The author must approve this interaction.", systemImage: "clock")
                    }
                    if model.draft.visibility == .direct, let service = client as? any SocialService {
                        NavigationLink("Add Recipient") { RecipientPicker(client: service, model: model) }
                    }
                    if let quote = model.draft.quoteID {
                        Label("Quoting post \(quote)", systemImage: "quote.bubble")
                    }
                    if let article = Binding($model.draft.article) {
                        TextField("Article Title", text: article.title)
                        TextField("Summary", text: article.summary, axis: .vertical)
                        TextField("Hashtags", text: article.tags)
                        if !article.wrappedValue.isValid {
                            Text(
                                "Use a title of 1–200 characters, a summary up to 500 characters and up to 10 hashtags."
                            ).font(.caption)
                        }
                        Text("Write the article body in Markdown.").font(.caption)
                        HStack {
                            Button("Bold", systemImage: "bold") { insert(prefix: "**", suffix: "**") }
                                .keyboardShortcut("b", modifiers: .command)
                            Button("Link", systemImage: "link") { insert(prefix: "[", suffix: "](https://)") }
                                .keyboardShortcut("k", modifiers: .command)
                            PhotosPicker(selection: $inlineImage, matching: .images, preferredItemEncoding: .compatible)
                            {
                                Label("Insert Image", systemImage: "photo")
                            }.disabled(uploadingImage)
                            TakePhotoButton { jpeg in
                                uploadInlineImage { try await CameraPhoto.write(jpeg) }
                            }.disabled(uploadingImage)
                        }.buttonStyle(.borderless).labelStyle(.iconOnly)
                        if uploadingImage { ProgressView("Uploading image…") }
                    }
                    TextEditor(text: $model.draft.text, selection: $selection)
                        .frame(minHeight: textHeight)
                        .focused($writing)
                        .accessibilityLabel("Post text")
                        .accessibilityIdentifier("post-text")
                    HStack {
                        if client != nil {
                            Button("Add Emoji", systemImage: "face.smiling") { pickingEmoji = true }
                        }
                        Spacer()
                        if let remaining = model.remaining {
                            Text(remaining, format: .number)
                                .foregroundStyle(remaining < 0 ? Color.red : Color.secondary)
                                .accessibilityLabel("Characters remaining: \(remaining)")
                        }
                    }
                    if model.draft.article == nil {
                        TextField("Content warning", text: $model.draft.spoilerText, axis: .vertical)
                    } else if let client {
                        NavigationLink("Preview Article") { ArticlePreviewScreen(client: client, draft: model.draft) }
                    }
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
                    if model.draft.eventID != nil {
                        Label("Event Board", systemImage: "calendar")
                    } else if model.draft.isNewMessage {
                        Label("Direct Message", systemImage: "lock")
                    } else {
                        Picker("Visibility", selection: $model.draft.visibility) {
                            ForEach(model.visibilities, id: \.self) { visibility in
                                Text(visibility.title).tag(visibility)
                            }
                        }
                    }
                    if model.draft.eventID == nil && model.draft.editingArticleID == nil
                        && model.draft.visibility != .direct
                    {
                        NavigationLink("Interaction Settings") { InteractionEditor(draft: $model.draft) }
                    }
                    TextField("Language", text: $model.draft.language)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } footer: {
                    if model.draft.eventID != nil {
                        Text("Only readers of this event’s board can see your post.")
                    } else {
                        Text(model.draft.visibility.audience)
                    }
                    if model.draft.visibility == .direct {
                        Text("Include each recipient’s @handle in your message.")
                    }
                    if let ceiling = model.account.permittedVisibilities?.first, ceiling != .public {
                        Text("Your account can post up to \(Text(ceiling.title)).")
                    }
                    Text("Enter a language tag such as en or ja, or leave blank for your account default.")
                    if model.draft.language.count > 35 {
                        Text("Use at most 35 characters for the language tag.").foregroundStyle(.red)
                    }
                }
                if model.draft.editingArticleID == nil && (model.mayWriteArticle || model.draft.article != nil)
                    && (model.draft.canBeArticle || model.draft.article != nil)
                {
                    Toggle(
                        "Write an Article",
                        isOn: Binding(
                            get: { model.draft.article != nil },
                            set: { model.draft.article = $0 ? ArticleDraft() : nil })
                    )
                    .disabled(model.isAddingMedia || model.isAutosaving || uploadingImage)
                }
                if model.draft.article == nil && model.draft.attachmentCount == 0 && !model.isAddingMedia {
                    PollEditor(poll: $model.draft.poll)
                }
                if model.draft.poll == nil { media }
                if client != nil && model.draft.eventID == nil && model.draft.editingArticleID == nil {
                    Section("Server Draft") {
                        if model.serverConflict {
                            Text("A newer draft exists on the server. Your edits are still on this device.")
                            Button("Save as a New Draft") { model.saveAsCopy() }
                        } else if model.isAutosaving {
                            ProgressView("Saving article…")
                        } else if model.autosaveFailed, let client {
                            Text("Article saved on this device only.")
                            Button("Retry Autosave") { Task { await model.autosave(using: client) } }
                        } else if model.lastSaved == model.draft, model.draft.article != nil {
                            Label("Article saved on server", systemImage: "checkmark")
                        }
                        if let date = model.draft.scheduledAt {
                            Text(
                                "Currently scheduled for \(date, format: .dateTime.year().month().day().hour().minute())"
                            )
                        }
                        Button("Save Draft on Server", action: model.saveOnServer)
                            .disabled(!model.canSaveOnServer || uploadingImage)
                        LabeledContent("Time Zone", value: timeZone.identifier)
                        DatePicker("Publish At", selection: $publishAt, in: Date.now...)
                        Button("Schedule Post") { model.schedule(at: publishAt) }
                            .disabled(!model.canSaveOnServer || uploadingImage || !model.canSend || publishAt <= .now)
                    }
                }
            }
            .navigationTitle(
                model.draft.eventID != nil
                    ? LocalizedStringKey("Event Board")
                    : model.draft.isNewMessage
                        ? LocalizedStringKey("New Message") : model.draft.replyTo == nil ? "New Post" : "Reply"
            )
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                        .disabled(model.hasUnsavedChanges || model.isAddingMedia)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(
                        model.draft.editingArticleID == nil ? LocalizedStringKey("Post") : "Save Changes",
                        action: model.send
                    ).disabled(!model.canSend || uploadingImage)
                }
            }
            .sheet(isPresented: $pickingEmoji) {
                if let client {
                    EmojiPicker(client: client) { value in insert(prefix: value) }
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .task(id: model.draft) {
                guard let client, model.draft.article != nil, model.draft != model.lastSaved else { return }
                do { try await Task.sleep(for: .milliseconds(1400)) } catch { return }
                // A new keystroke cancels the debounce, never a write whose returned ETag we need.
                let write = Task { await model.autosave(using: client) }
                await write.value
            }
            .onChange(of: inlineImage) { _, selected in
                guard let selected else { return }
                inlineImage = nil
                uploadInlineImage {
                    guard let image = try await selected.loadTransferable(type: PickedMedia.self) else {
                        throw CocoaError(.fileReadUnknown)
                    }
                    return image.url
                }
            }
            .onAppear {
                writing = true
                if let date = model.draft.scheduledAt, date > .now { publishAt = date }
            }
            .onChange(of: model.isFinished) { if model.isFinished { dismiss() } }
            .alert("Could Not Complete Action", isPresented: showingError) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(model.errorMessage ?? "")
            }
        }
        .interactiveDismissDisabled(model.hasUnsavedChanges || model.isAddingMedia)
    }

    private func uploadInlineImage(_ load: @escaping @MainActor () async throws -> URL) {
        guard let client, !uploadingImage else { return }
        uploadingImage = true
        Task {
            defer { uploadingImage = false }
            do {
                let url = try await load()
                let file = try ImportedMedia(url: url, temporary: true)
                defer { file.release() }
                let id = try await client.articleImage(file.url, mime: file.mimeType)
                guard model.draft.article != nil, !model.isFinished else { return }
                insert(prefix: "![", suffix: "](media:\(id))")
            } catch { model.errorMessage = socialError(error) }
        }
    }

    private func insert(prefix: String, suffix: String = "") {
        var text = model.draft.text
        if let selection, case .selection(let range) = selection.indices, range.upperBound <= text.endIndex,
            text.indices.contains(range.lowerBound) || range.lowerBound == text.endIndex,
            text.indices.contains(range.upperBound) || range.upperBound == text.endIndex
        {
            let selected = suffix.isEmpty ? "" : String(text[range])
            text.replaceSubrange(range, with: prefix + selected + suffix)
        } else {
            text.append(prefix + suffix)
        }
        selection = nil
        model.draft.text = text
    }

    private var showingError: Binding<Bool> {
        Binding(get: { model.errorMessage != nil }, set: { if !$0 { model.errorMessage = nil } })
    }

    private var media: some View {
        Section(model.draft.article == nil ? LocalizedStringKey("Media") : "Cover Image") {
            if let saved = Binding($model.draft.savedMedia) {
                ForEach(saved) { $attachment in
                    TextField("Media description", text: $attachment.description, axis: .vertical)
                    if attachment.fromPost != true && model.draft.editingArticleID == nil {
                        AttachmentFocusEditor(point: $attachment.focus)
                    }
                    Button("Remove", role: .destructive) {
                        let id = attachment.id
                        model.draft.savedMedia?.removeAll { $0.id == id }
                    }
                }
            }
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
                    if attachment.mimeType.hasPrefix("image/") { AttachmentFocusEditor(point: $attachment.focus) }
                }
            }
            if model.isAddingMedia {
                ProgressView("Adding media…")
            } else if model.draft.attachmentCount < (model.draft.article == nil ? 4 : 1) {
                TakePhotoButton { jpeg in
                    Task {
                        await model.addMedia {
                            let url = try await CameraPhoto.write(jpeg)
                            return try ImportedMedia(url: url, temporary: true)
                        }
                    }
                }
                .accessibilityIdentifier("take-photo")
                PhotosPicker(
                    selection: $picked, matching: model.draft.article == nil ? .any(of: [.images, .videos]) : .images,
                    preferredItemEncoding: .compatible
                ) {
                    Label("Photos and Videos", systemImage: "photo.on.rectangle")
                }
                Button("Add media", systemImage: "paperclip") { choosingFile = true }
            }
            if model.draft.attachmentCount > 0 || model.draft.article != nil {
                if model.needsDescriptions { Text("Describe each attachment before posting.").foregroundStyle(.orange) }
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
        .fileImporter(
            isPresented: $choosingFile,
            allowedContentTypes: model.draft.article == nil ? [.image, .movie, .audio] : [.image]
        ) { result in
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

private struct AttachmentFocusEditor: View {
    @Binding var point: AttachmentFocus?
    var body: some View {
        Toggle(
            "Set Image Focal Point", isOn: Binding(get: { point != nil }, set: { point = $0 ? AttachmentFocus() : nil })
        )
        if let value = Binding($point) {
            Slider(value: value.x, in: -1...1, step: 0.05) {
                Text("Horizontal")
            } minimumValueLabel: {
                Text("Left")
            } maximumValueLabel: {
                Text("Right")
            }
            Slider(value: value.y, in: -1...1, step: 0.05) {
                Text("Vertical")
            } minimumValueLabel: {
                Text("Bottom")
            } maximumValueLabel: {
                Text("Top")
            }
        }
    }
}

import Domain
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ComposerScreen: View {
    @Bindable var model: PostComposer
    var client: (any DraftService)?

    private enum Field: Hashable {
        case body, warning, title, summary, tags
        case description(String)
    }

    @FocusState private var field: Field?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.timeZone) private var timeZone
    @State private var previewRequest = 0
    @State private var firstAppearance = true
    @State private var options = false
    @State private var showingWarning = false
    @State private var editingPoll = false
    @State private var publishAt = Date.now.addingTimeInterval(3600)
    @State private var pickingEmoji = false
    @State private var inlineImage: PhotosPickerItem?
    @State private var uploadingImage = false
    @State private var selection: TextSelection?
    @State private var emojiSelection: TextSelection?
    @State private var choosingFile = false
    @State private var picked: PhotosPickerItem?
    @State private var thumbnails = [String: CGImage]()
    @ScaledMetric private var thumbnailSize: CGFloat = 80
    @ScaledMetric private var visibilityHeight: CGFloat = 44
    @ScaledMetric(relativeTo: .title3) private var textHeight: CGFloat = 180

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    author
                    context
                    if let article = Binding($model.draft.article) {
                        TextField("Article Title", text: article.title, axis: .vertical)
                            .font(.title2.bold()).focused($field, equals: .title)
                    } else if showingWarning || !model.draft.spoilerText.isEmpty {
                        warning
                    }
                    editor
                    if model.draft.article != nil { articleTools }
                    if model.draft.poll != nil { pollSummary }
                    if model.draft.attachmentCount > 0 || model.isAddingMedia || model.draft.article != nil {
                        media
                    }
                    saveStatus
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 12)
                .frame(maxWidth: 740, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom, spacing: 0) { actionBar }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") {
                        field = nil
                        dismiss()
                    }
                    .disabled(model.hasUnsavedChanges || model.isAddingMedia || uploadingImage)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.draft.editingArticleID == nil ? LocalizedStringKey("Post") : "Save Changes") {
                        field = nil
                        model.send()
                    }
                    .disabled(!model.canSend || uploadingImage)
                }
            }
            .sheet(isPresented: $pickingEmoji, onDismiss: { field = .body }) {
                if let client {
                    EmojiPicker(client: client) { value in
                        insert(prefix: value, at: emojiSelection)
                    }
                }
            }
            .sheet(isPresented: $options, onDismiss: { if !model.isFinished { field = .body } }) {
                settings
            }
            .sheet(isPresented: $editingPoll, onDismiss: { field = .body }) {
                NavigationStack {
                    Form { PollEditor(poll: $model.draft.poll) }
                        .navigationTitle("Poll")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Done") { editingPoll = false }
                            }
                        }
                        .onChange(of: model.draft.poll == nil) { if model.draft.poll == nil { editingPoll = false } }
                }
            }
            .task {
                guard firstAppearance else { return }
                firstAppearance = false
                showingWarning = !model.draft.spoilerText.isEmpty
                if let date = model.draft.scheduledAt, date > .now { publishAt = date }
                await Task.yield()
                guard field == nil, !Task.isCancelled else { return }
                selection = TextSelection(insertionPoint: model.draft.text.endIndex)
                field = .body
            }
            .onChange(of: model.isFinished) {
                if model.isFinished {
                    options = false
                    dismiss()
                }
            }
            .alert("Could Not Complete Action", isPresented: showingError) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(model.errorMessage ?? "")
            }
        }
        .interactiveDismissDisabled(model.hasUnsavedChanges || model.isAddingMedia || uploadingImage)
        .task(id: previewRequest) {
            if let client = client as? any SocialService { await model.restoreSource(using: client) }
        }
        .task(id: model.draft) {
            guard let client, model.draft.article != nil, model.draft != model.lastSaved else { return }
            do { try await Task.sleep(for: .milliseconds(1400)) } catch { return }
            // A new keystroke cancels the debounce, never a write whose returned ETag we need.
            let write = Task { await model.autosave(using: client) }
            await write.value
        }
        .onChange(of: model.draft.media) { before, after in
            // An article autosave replaces the staged cover with the server attachment.
            if model.draft.article != nil, let previous = before.first, after.isEmpty,
                let saved = model.draft.savedMedia?.first
            {
                thumbnails[saved.id] = thumbnails.removeValue(forKey: previous.id)
            }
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
    }

    private var title: LocalizedStringKey {
        if model.draft.eventID != nil { return "Event Board" }
        if model.draft.quoteID != nil { return "Quote Post" }
        if model.draft.isNewMessage { return "New Message" }
        if model.draft.article != nil { return "Article" }
        return model.draft.replyTo == nil ? "New Post" : "Reply"
    }

    private var author: some View {
        HStack(spacing: 10) {
            HandleText(address: model.account.address)
                .lineLimit(1).truncationMode(.middle)
                .foregroundStyle(.secondary)
            Spacer(minLength: 0)
            if model.draft.eventID != nil {
                Label("Event Board", systemImage: "calendar")
            } else if model.visibilities.isEmpty || model.visibilities == [model.draft.visibility] {
                Label(model.draft.visibility.title, systemImage: model.draft.visibility.symbol)
            } else {
                Menu {
                    ForEach(model.visibilities, id: \.self) { visibility in
                        Button {
                            model.draft.visibility = visibility
                        } label: {
                            Label(
                                visibility.title,
                                systemImage: visibility == model.draft.visibility ? "checkmark" : visibility.symbol)
                        }
                    }
                } label: {
                    HStack(spacing: 5) {
                        Label(model.draft.visibility.title, systemImage: model.draft.visibility.symbol)
                        Image(systemName: "chevron.down").font(.caption2.bold())
                    }
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .background(Color.accentColor.opacity(0.1), in: Capsule())
                    .frame(minHeight: visibilityHeight)
                }
                .accessibilityLabel("Visibility")
                .accessibilityValue(Text(model.draft.visibility.title))
                .accessibilityIdentifier("post-visibility")
                .layoutPriority(1)
            }
        }
        .font(.subheadline.weight(.medium))
    }

    @ViewBuilder private var context: some View {
        if model.draft.missingTarget == true {
            Text("The original post is unavailable. This will be a separate post.").foregroundStyle(.orange)
        }
        if model.targetID != nil {
            VStack(alignment: .leading, spacing: 6) {
                if model.draft.quoteID != nil {
                    Label("Quoting", systemImage: "quote.bubble")
                } else {
                    Label("Replying to", systemImage: "arrowshape.turn.up.left")
                }
                if let source = model.source {
                    PostContextCard(item: source)
                        .accessibilityIdentifier("composer-source")
                } else if model.previewFailed || model.targetUnavailable {
                    Text("The original post is unavailable.").foregroundStyle(.secondary)
                    Button("Try Again") { previewRequest += 1 }
                } else {
                    ProgressView("Loading original post…")
                }
                if model.visibilities.isEmpty {
                    Text("No permitted audience is available for this post.").foregroundStyle(.orange)
                } else if !model.visibilities.contains(model.draft.visibility) {
                    if model.draft.quoteIsRemote == true {
                        Text(
                            "Quotes of posts from another server must be Public or Unlisted. Choose an audience in Visibility to continue."
                        ).foregroundStyle(.orange)
                    } else {
                        Text("Choose an available audience in Visibility to continue.").foregroundStyle(.orange)
                    }
                } else if model.draft.eventID == nil {
                    Text(model.draft.visibility.audience).foregroundStyle(.secondary)
                }
            }
            .font(.footnote)
        }
        if model.draft.needsApproval == true {
            Label("The author must approve this interaction.", systemImage: "clock")
        }
        if model.draft.visibility == .direct && model.draft.eventID == nil {
            if let service = client as? any SocialService {
                NavigationLink("Add Recipient") { RecipientPicker(client: service, model: model) }
            }
            Text("Include each recipient’s @handle in your message.").font(.footnote).foregroundStyle(.secondary)
        }
    }

    private var prompt: LocalizedStringKey {
        if model.draft.article != nil { return "Write the article body in Markdown." }
        if model.draft.visibility == .direct && model.draft.eventID == nil { return "Write a message…" }
        return model.draft.replyTo == nil ? "What’s happening?" : "Write a reply…"
    }

    private var editor: some View {
        TextEditor(text: $model.draft.text, selection: $selection)
            .font(.title3)
            .scrollContentBackground(.hidden)
            .frame(height: min(textHeight, 320))
            .focused($field, equals: .body)
            .overlay(alignment: .topLeading) {
                if model.draft.text.isEmpty {
                    Text(prompt)
                        .font(.title3).foregroundStyle(.secondary)
                        .padding(.horizontal, 5).padding(.vertical, 8)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .padding(.horizontal, -5)
            .accessibilityLabel("Post text")
            .accessibilityIdentifier("post-text")
    }

    private var warning: some View {
        HStack {
            TextField("Content warning", text: $model.draft.spoilerText, axis: .vertical)
                .focused($field, equals: .warning)
            if model.draft.spoilerText.isEmpty {
                Button("Close", systemImage: "xmark.circle.fill") {
                    showingWarning = false
                    field = .body
                }.labelStyle(.iconOnly)
            }
        }
        .padding(12).background(.quaternary, in: RoundedRectangle(cornerRadius: 14))
    }

    private var actionBar: some View {
        VStack(spacing: 0) {
            Divider()
            HStack(spacing: 0) {
                ScrollView(.horizontal) {
                    HStack(spacing: 0) {
                        mediaButtons
                        if client != nil {
                            Button("Add Emoji", systemImage: "face.smiling") {
                                emojiSelection = selection
                                field = nil
                                pickingEmoji = true
                            }
                        }
                        if model.draft.article == nil {
                            Button("Content warning", systemImage: "exclamationmark.shield") {
                                showingWarning = true
                                field = .warning
                            }
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .fixedSize(horizontal: false, vertical: true)
                .labelStyle(.iconOnly)
                .buttonStyle(ComposerIconStyle())
                Button("Post Options", systemImage: "slider.horizontal.3") {
                    field = nil
                    options = true
                }
                .labelStyle(.iconOnly)
                .buttonStyle(ComposerIconStyle())
                .accessibilityIdentifier("post-options")
                if let remaining = model.remaining {
                    Text(remaining, format: .number)
                        .font(.subheadline.weight(.semibold)).monospacedDigit()
                        .foregroundStyle(remaining < 0 ? Color.red : Color.secondary)
                        .fixedSize()
                        .accessibilityLabel("Characters remaining: \(remaining)")
                        .accessibilityIdentifier("post-remaining")
                        .padding(.horizontal, 6)
                }
                if field != nil {
                    Button("Hide Keyboard", systemImage: "keyboard.chevron.compact.down") { field = nil }
                        .labelStyle(.iconOnly).buttonStyle(ComposerIconStyle())
                }
            }
            .padding(.horizontal, 8).padding(.vertical, 4)
            .frame(maxWidth: 740)
        }
        .background(.regularMaterial)
    }

    @ViewBuilder private var mediaButtons: some View {
        HStack(spacing: 0) {
            PhotosPicker(
                selection: $picked, matching: model.draft.article == nil ? .any(of: [.images, .videos]) : .images,
                preferredItemEncoding: .compatible
            ) {
                Label(
                    model.draft.article == nil ? LocalizedStringKey("Photos and Videos") : "Cover Image",
                    systemImage: "photo.on.rectangle")
            }
            .accessibilityIdentifier("post-photos")
            TakePhotoButton { jpeg in
                addMedia {
                    let url = try await CameraPhoto.write(jpeg)
                    return try ImportedMedia(url: url, temporary: true)
                }
            }
            .accessibilityIdentifier("take-photo")
            Button("Add media", systemImage: "paperclip") { choosingFile = true }
        }
        .disabled(!model.canAttach)
        .onChange(of: picked) { _, item in
            guard let item else { return }
            picked = nil
            addMedia {
                guard let file = try await item.loadTransferable(type: PickedMedia.self) else {
                    throw CocoaError(.fileReadUnknown)
                }
                return try ImportedMedia(url: file.url, temporary: true)
            }
        }
        .fileImporter(
            isPresented: $choosingFile,
            allowedContentTypes: model.draft.article == nil ? [.image, .movie, .audio] : [.image]
        ) { result in
            Task { @MainActor in
                guard case .success(let url) = result else { return }
                addMedia { try ImportedMedia(url: url, temporary: false) }
            }
        }
    }

    private func addMedia(_ load: @escaping @MainActor () async throws -> ImportedMedia) {
        Task {
            var thumbnail: CGImage?
            let attachment = await model.addMedia {
                let source = try await load()
                thumbnail = await ComposerThumbnail.make(source.url, mimeType: source.mimeType)
                return source
            }
            if let attachment { thumbnails[attachment.id] = thumbnail }
        }
    }

    private var settings: some View {
        NavigationStack {
            Form {
                if canUseServer {
                    Section {
                        Button("Save Draft on Server", systemImage: "tray.and.arrow.down", action: model.saveOnServer)
                            .disabled(!model.canSaveOnServer || uploadingImage)
                        DisclosureGroup("Schedule Post") {
                            LabeledContent("Time Zone", value: timeZone.identifier)
                            DatePicker("Publish At", selection: $publishAt, in: Date.now...)
                            Button("Schedule Post") { model.schedule(at: publishAt) }
                                .disabled(
                                    !model.canSaveOnServer || uploadingImage || !model.canSend || publishAt <= .now)
                        }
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
                Section {
                    if model.draft.eventID == nil && model.draft.editingArticleID == nil
                        && model.draft.visibility != .direct
                    {
                        NavigationLink("Interaction Settings") { InteractionEditor(draft: $model.draft) }
                    }
                    TextField("Language", text: $model.draft.language)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                } footer: {
                    if model.draft.eventID != nil {
                        Text("Only readers of this event’s board can see your post.")
                    } else {
                        Text(model.draft.visibility.audience)
                    }
                    if let ceiling = model.account.permittedVisibilities?.first, ceiling != .public {
                        Text("Your account can post up to \(Text(ceiling.title)).")
                    }
                    Text("Enter a language tag such as en or ja, or leave blank for your account default.")
                    if model.draft.language.count > 35 {
                        Text("Use at most 35 characters for the language tag.").foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Post Options")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { options = false }
                }
            }
            .alert("Could Not Complete Action", isPresented: showingError) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(model.errorMessage ?? "")
            }
        }
    }

    private var canUseServer: Bool {
        client != nil && model.draft.eventID == nil && model.draft.editingArticleID == nil
    }

    @ViewBuilder private var saveStatus: some View {
        if model.hasUnsavedChanges {
            Text("Draft not saved. Check the space available on this device.").foregroundStyle(.red)
            Button("Retry Save", action: model.save)
        }
        if canUseServer {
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
                Text("Currently scheduled for \(date, format: .dateTime.year().month().day().hour().minute())")
            }
        }
    }

    @ViewBuilder private var articleTools: some View {
        if let article = Binding($model.draft.article) {
            HStack {
                Button("Bold", systemImage: "bold") { insert(prefix: "**", suffix: "**") }
                    .keyboardShortcut("b", modifiers: .command)
                Button("Link", systemImage: "link") { insert(prefix: "[", suffix: "](https://)") }
                    .keyboardShortcut("k", modifiers: .command)
                PhotosPicker(selection: $inlineImage, matching: .images, preferredItemEncoding: .compatible) {
                    Label("Insert Image", systemImage: "photo")
                }.disabled(uploadingImage)
                TakePhotoButton { jpeg in
                    uploadInlineImage { try await CameraPhoto.write(jpeg) }
                }.disabled(uploadingImage)
                Spacer()
                if let client {
                    NavigationLink {
                        ArticlePreviewScreen(client: client, draft: model.draft)
                    } label: {
                        Label("Preview Article", systemImage: "eye")
                    }
                }
            }
            .buttonStyle(ComposerIconStyle()).labelStyle(.iconOnly)
            if uploadingImage { ProgressView("Uploading image…") }
            TextField("Summary", text: article.summary, axis: .vertical).focused($field, equals: .summary)
            TextField("Hashtags", text: article.tags).focused($field, equals: .tags)
            if !article.wrappedValue.isValid {
                Text("Use a title of 1–200 characters, a summary up to 500 characters and up to 10 hashtags.")
                    .font(.caption)
            }
        }
    }

    @ViewBuilder private var pollSummary: some View {
        if let poll = model.draft.poll {
            Button {
                field = nil
                editingPoll = true
            } label: {
                Label("Poll", systemImage: "chart.bar")
                Spacer()
                Text(poll.options.joined(separator: " · ")).lineLimit(1)
                Image(systemName: "chevron.right")
            }
            .buttonStyle(.bordered)
            if !poll.isValid {
                Text("Enter two to four distinct choices up to 50 characters each.").font(.footnote)
            }
        }
    }

    @ViewBuilder private var media: some View {
        if model.draft.article != nil { Text("Cover Image").font(.headline) }
        if let saved = Binding($model.draft.savedMedia) {
            ForEach(saved) { $attachment in
                attachmentRow(
                    id: attachment.id, name: nil, symbol: "photo", description: $attachment.description,
                    focus: attachment.fromPost != true && model.draft.editingArticleID == nil ? $attachment.focus : nil
                ) {
                    let id = attachment.id
                    model.draft.savedMedia?.removeAll { $0.id == id }
                }
            }
        }
        ForEach($model.draft.media) { $attachment in
            let image = attachment.mimeType.hasPrefix("image/")
            let video = attachment.mimeType.hasPrefix("video/")
            attachmentRow(
                id: attachment.id, name: attachment.name, symbol: image ? "photo" : video ? "video" : "waveform",
                description: $attachment.description, focus: image ? $attachment.focus : nil
            ) {
                let id = attachment.id
                model.draft.media.removeAll { $0.id == id }
            }
        }
        if model.isAddingMedia { ProgressView("Adding media…") }
        if model.needsDescriptions { Text("Describe each attachment before posting.").foregroundStyle(.orange) }
        if model.draft.attachmentCount > 0 || model.draft.article != nil {
            Toggle("Sensitive media", isOn: $model.draft.sensitive)
        }
    }

    private func attachmentRow(
        id: String, name: String?, symbol: String, description: Binding<String>, focus: Binding<AttachmentFocus?>?,
        remove: @escaping () -> Void
    ) -> some View {
        VStack(alignment: .leading) {
            HStack(alignment: .top) {
                ZStack {
                    Color.secondary.opacity(0.1)
                    if let thumbnail = thumbnails[id] {
                        Image(decorative: thumbnail, scale: 1).resizable().scaledToFill()
                    } else {
                        Image(systemName: symbol).font(.title2)
                    }
                }
                .frame(width: thumbnailSize, height: thumbnailSize)
                .clipShape(RoundedRectangle(cornerRadius: 12))
                .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    if let name, thumbnails[id] == nil {
                        Text(verbatim: name).lineLimit(1).truncationMode(.middle).font(.caption)
                    }
                    TextField("Media description", text: description, axis: .vertical)
                        .lineLimit(2...5)
                        .focused($field, equals: .description(id))
                }
                Button("Remove", systemImage: "xmark.circle.fill", role: .destructive) {
                    thumbnails[id] = nil
                    remove()
                }
                .labelStyle(.iconOnly).buttonStyle(ComposerIconStyle())
            }
            if let focus {
                DisclosureGroup("Image Options") { AttachmentFocusEditor(point: focus) }
                    .font(.subheadline)
            }
        }
        .padding(12)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 18))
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

    private func insert(prefix: String, suffix: String = "", at saved: TextSelection? = nil) {
        var text = model.draft.text
        var offset = text.count + prefix.count
        if let selection = saved ?? selection, case .selection(let range) = selection.indices,
            range.upperBound <= text.endIndex,
            text.indices.contains(range.lowerBound) || range.lowerBound == text.endIndex,
            text.indices.contains(range.upperBound) || range.upperBound == text.endIndex
        {
            let selected = suffix.isEmpty ? "" : String(text[range])
            offset = text.distance(from: text.startIndex, to: range.lowerBound) + prefix.count + selected.count
            text.replaceSubrange(range, with: prefix + selected + suffix)
        } else {
            text.append(prefix + suffix)
        }
        model.draft.text = text
        let cursor = text.index(text.startIndex, offsetBy: min(offset, text.count))
        selection = TextSelection(insertionPoint: cursor)
    }

    private var showingError: Binding<Bool> {
        Binding(get: { model.errorMessage != nil }, set: { if !$0 { model.errorMessage = nil } })
    }

}

private struct ComposerIconStyle: ButtonStyle {
    @ScaledMetric private var size: CGFloat = 44

    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.title3)
            .foregroundStyle(Color.accentColor)
            .frame(minWidth: size, minHeight: size)
            .contentShape(Rectangle())
            .opacity(enabled ? (configuration.isPressed ? 0.5 : 1) : 0.35)
    }
}

extension PostVisibility {
    fileprivate var symbol: String {
        switch self {
        case .public: "globe"
        case .local: "building.2"
        case .unlisted: "lock.open"
        case .private: "person.2"
        case .direct: "lock"
        }
    }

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

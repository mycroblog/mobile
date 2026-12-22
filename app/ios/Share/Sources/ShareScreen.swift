import Domain
import SwiftUI
import UIKit

struct ShareScreen: View {
    @Bindable var model: ShareModel
    @State private var discarding = false
    @ScaledMetric(relativeTo: .body) private var textHeight: CGFloat = 108
    @ScaledMetric(relativeTo: .body) private var thumbnailSize: CGFloat = 56

    /// The description of `media`, which may be removed while its field has the keyboard.
    private func description(of media: DraftMedia) -> Binding<String> {
        Binding(
            get: { model.input.draft.media.first { $0.id == media.id }?.description ?? media.description },
            set: { text in
                guard let index = model.input.draft.media.firstIndex(where: { $0.id == media.id }) else { return }
                model.input.draft.media[index].description = text
            })
    }

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("New Post")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if case .unsent = model.phase {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done", action: model.finish)
                        }
                    } else if canCancel {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel", role: .cancel) {
                                if model.hasWriting { discarding = true } else { model.cancel() }
                            }
                            .confirmationDialog(
                                "Discard this post?", isPresented: $discarding, titleVisibility: .visible
                            ) {
                                Button("Discard", role: .destructive, action: model.cancel)
                                Button("Keep Editing", role: .cancel) {}
                            }
                        }
                        if case .editing = model.phase {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Post") { Task { await model.post() } }
                                    .disabled(!model.input.canPost || model.preparingLink)
                            }
                        }
                    }
                }
                .alert("Could Not Start Posting", isPresented: $model.couldNotStart) {
                    Button("OK", role: .cancel) {}
                } message: {
                    Text("Check that you are signed in and have space on this device, then try again.")
                }
        }
        .environment(
            \.timeZone,
            model.input.account?.postingDefaults?.timeZone.flatMap { TimeZone(identifier: $0) } ?? .autoupdatingCurrent
        )
        .task { await model.prepare() }
    }

    private var canCancel: Bool {
        switch model.phase {
        case .editing, .loading, .invalid: true
        case .sending, .unsent, .closed: false
        }
    }

    @ViewBuilder private var content: some View {
        if model.input.accounts.isEmpty {
            ContentUnavailableView(
                "Sign In Required", systemImage: "person.crop.circle",
                description: Text("Open mycroblog and sign in before sharing a post."))
        } else {
            switch model.phase {
            case .loading:
                ProgressView("Preparing post…")
            case .invalid(let failure):
                ContentUnavailableView(
                    "Could Not Share", systemImage: "exclamationmark.triangle",
                    description: Text(message(for: failure)))
            case .editing:
                editor
            case .sending:
                ProgressView("Posting…")
            case .unsent:
                ContentUnavailableView(
                    "Post Not Sent", systemImage: "exclamationmark.triangle",
                    description: Text("Your post was saved as unsent. Open mycroblog to try again."))
            case .closed:
                EmptyView()
            }
        }
    }

    private var editor: some View {
        Form {
            Group {
                Section {
                    accountRow
                    if model.input.sharedLink != nil {
                        Button("Use Share Link Details") { Task { await model.useLink() } }
                    }
                    if model.input.draft.replyTo != nil { target("Replying to") }
                    if model.input.draft.quoteID != nil { target("Quoting") }
                    if model.input.draft.missingTarget == true {
                        Text("Original post unavailable. This is a new post.")
                    }
                    if model.input.draft.needsApproval == true { Text("The author must approve this interaction.") }
                    TextEditor(text: $model.input.draft.text)
                        .frame(minHeight: textHeight)
                        .accessibilityLabel("Post text")
                        .accessibilityIdentifier("post-text")
                    TextField("Content warning", text: $model.input.draft.spoilerText, axis: .vertical)
                } footer: {
                    if let obstacle = model.input.obstacle, let reason = reason(obstacle) {
                        Text(reason)
                    } else if let remaining = model.input.remaining {
                        Text("Characters remaining: \(remaining)")
                    }
                }
                if !model.input.draft.media.isEmpty {
                    Section("Media") {
                        ForEach(model.input.draft.media) { media in
                            VStack(alignment: .leading, spacing: 6) {
                                HStack {
                                    preview(of: media)
                                    Spacer()
                                    Button("Remove", role: .destructive) { model.remove(media) }
                                        .buttonStyle(.borderless)
                                }
                                TextField("Media description", text: description(of: media), axis: .vertical)
                            }
                        }
                        Toggle("Sensitive media", isOn: $model.input.draft.sensitive)
                    }
                }
                Section {
                    Picker("Visibility", selection: $model.input.draft.visibility) {
                        ForEach(model.input.visibilities, id: \.self) { value in
                            Text(visibilityTitle(value))
                                .tag(value)
                        }
                    }
                    .pickerStyle(.menu)
                    NavigationLink {
                        ShareLanguages(language: $model.input.draft.language)
                    } label: {
                        LabeledContent("Language") {
                            if model.input.draft.language.isEmpty {
                                Text("Automatic")
                            } else {
                                Text(verbatim: LanguageNames.name(of: model.input.draft.language))
                            }
                        }
                    }
                }
            }
            // The lines start at the margin of the row, not behind a picture.
            .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
        }
        .disabled(model.preparingLink)
        .scrollDismissesKeyboard(.interactively)
    }

    @ViewBuilder private var accountRow: some View {
        if model.input.accounts.count > 1 {
            Picker(selection: $model.input.accountID) {
                ForEach(model.input.accounts) { account in
                    ShareAccountLabel(account: account).tag(Optional(account.id))
                }
            } label: {
                Text("Account")
            } currentValueLabel: {
                if let account = model.input.account { address(of: account) } else { Text("Choose an account") }
            }
            .pickerStyle(.navigationLink)
            .disabled(model.input.draft.separateDraft == true)
        } else if let account = model.input.account {
            ShareAccountLabel(account: account)
        }
    }

    /// The post that the shared link answers or quotes, by its author and the beginning of its text.
    private func target(_ title: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.footnote).foregroundStyle(.secondary)
            if let item = model.target {
                Text(verbatim: item.author.handle ?? item.author.displayName.plainText).font(.subheadline.bold())
                Text(verbatim: item.post.displayedWarning?.plainText ?? item.post.content.plainText)
                    .font(.subheadline).lineLimit(3)
            } else {
                Text("The post in the link").font(.subheadline)
            }
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private func preview(of media: DraftMedia) -> some View {
        if let data = model.thumbnails[media.id], let image = UIImage(data: data) {
            Image(uiImage: image).resizable().scaledToFill()
                .frame(width: thumbnailSize, height: thumbnailSize)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .accessibilityLabel("Image")
        } else if media.mimeType.hasPrefix("video/") {
            Label("Video", systemImage: "film")
        } else if media.mimeType.hasPrefix("audio/") {
            Label("Audio", systemImage: "waveform")
        } else {
            Label("Image", systemImage: "photo")
        }
    }

    private func reason(_ obstacle: ShareInput.Obstacle) -> LocalizedStringKey? {
        switch obstacle {
        case .account: "Choose an account"
        case .empty: "Add text or media before posting."
        case .tooLong: "Characters over the limit: \(-(model.input.remaining ?? 0))"
        case .descriptions: "Describe each attachment before posting."
        case .recipient: "Include each recipient’s @handle in your message."
        case .unsupported: "This account cannot send the post with these settings."
        }
    }

    /// Break a long address without inserting hyphens into a host.
    private func address(of account: SignedInAccount) -> some View {
        Text(verbatim: account.address.map(String.init).joined(separator: "\u{200B}"))
            .accessibilityLabel(Text(verbatim: account.address))
    }

    private func visibilityTitle(_ value: PostVisibility) -> LocalizedStringKey {
        switch value {
        case .public: "Public"
        case .local: "Local"
        case .unlisted: "Unlisted"
        case .private: "Followers"
        case .direct: "Direct"
        }
    }

    private func message(for failure: ShareInput.Failure) -> LocalizedStringKey {
        switch failure {
        case .missing: "Share text, a web link or a media file."
        case .tooLarge: "Choose media files totaling at most 512 MiB."
        case .tooManyFiles: "Choose up to four media files."
        case .unsupported: "Check the link or file format and the space available on this device."
        }
    }
}

private struct ShareAccountLabel: View {
    let account: SignedInAccount
    @ScaledMetric(relativeTo: .body) private var size: CGFloat = 36

    var body: some View {
        HStack {
            AsyncImage(url: account.avatar) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Image(systemName: "person.crop.square.fill").resizable().foregroundStyle(.secondary)
            }
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: account.displayName).font(.headline)
                Text(verbatim: account.address).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }
}

/// The languages by name, those of the device first.
private struct ShareLanguages: View {
    @Binding var language: String
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var all: [String] = []

    private var shown: [String] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty else {
            return LanguageNames.unique((language.isEmpty ? [] : [language]) + LanguageNames.preferred + all)
        }
        return all.filter { LanguageNames.name(of: $0).localizedStandardContains(term) }
    }

    var body: some View {
        List {
            if query.isEmpty { row("", Text("Automatic")) }
            ForEach(shown, id: \.self) { row($0, Text(verbatim: LanguageNames.name(of: $0))) }
        }
        .overlay { if !query.isEmpty, shown.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query, prompt: "Search languages")
        .navigationTitle("Language")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { if all.isEmpty { all = LanguageNames.all } }
    }

    private func row(_ tag: String, _ name: Text) -> some View {
        Button {
            language = tag
            dismiss()
        } label: {
            HStack {
                name.foregroundStyle(Color.primary)
                Spacer(minLength: 0)
                if tag == language { Image(systemName: "checkmark").accessibilityHidden(true) }
            }
        }
        .accessibilityAddTraits(tag == language ? .isSelected : [])
    }
}

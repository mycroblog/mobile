import Domain
import SwiftUI

struct ShareScreen: View {
    @Bindable var model: ShareModel
    @ScaledMetric(relativeTo: .body) private var textHeight: CGFloat = 108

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
                            Button("Cancel", role: .cancel, action: model.cancel)
                        }
                        if case .editing = model.phase {
                            ToolbarItem(placement: .confirmationAction) {
                                Button("Post") { Task { await model.post() } }
                                    .disabled(!model.input.canPost)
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
            Section {
                if model.input.accounts.count > 1 {
                    Picker("Account", selection: $model.input.accountID) {
                        Text("Choose an account").tag(String?.none)
                        ForEach(model.input.accounts) { account in
                            address(of: account).tag(Optional(account.id))
                        }
                    }
                    .pickerStyle(.menu)
                } else if let account = model.input.account {
                    address(of: account)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                TextEditor(text: $model.input.draft.text)
                    .frame(minHeight: textHeight)
                    .accessibilityLabel("Post text")
                    .accessibilityIdentifier("post-text")
                TextField("Content warning", text: $model.input.draft.spoilerText, axis: .vertical)
            } footer: {
                if !model.input.hasText {
                    Text("Add a caption before posting.")
                }
            }
            if !model.input.draft.media.isEmpty {
                Section("Media") {
                    ForEach($model.input.draft.media) { $media in
                        VStack(alignment: .leading, spacing: 6) {
                            HStack {
                                Text(verbatim: media.name).lineLimit(1).truncationMode(.middle)
                                Spacer()
                                Button("Remove", role: .destructive) { model.remove(media) }
                                    .buttonStyle(.borderless)
                            }
                            TextField("Media description", text: $media.description, axis: .vertical)
                        }
                    }
                    Toggle("Sensitive media", isOn: $model.input.draft.sensitive)
                }
            }
            Section {
                Picker("Visibility", selection: $model.input.draft.visibility) {
                    Text("Public").tag(PostVisibility.public)
                    Text("Local").tag(PostVisibility.local)
                    Text("Unlisted").tag(PostVisibility.unlisted)
                    Text("Followers").tag(PostVisibility.private)
                    Text("Direct").tag(PostVisibility.direct)
                }
                .pickerStyle(.menu)
                TextField("Language", text: $model.input.draft.language)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            } footer: {
                if model.input.draft.language.count > 35 {
                    Text("Use at most 35 characters for the language tag.")
                }
            }
        }
        .scrollDismissesKeyboard(.interactively)
    }

    /// Break a long address without inserting hyphens into a host.
    private func address(of account: SignedInAccount) -> some View {
        Text(verbatim: account.address.map(String.init).joined(separator: "\u{200B}"))
            .accessibilityLabel(Text(verbatim: account.address))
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

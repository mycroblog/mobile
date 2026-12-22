import Accessibility
import Domain
import SwiftUI

/// The first screen before choosing a server, also presented as a sheet for additional accounts.
public struct ServerLookupScreen: View {
    @Bindable private var model: ServerLookupModel
    @Environment(\.dismiss) private var dismiss
    /// Whether the address field has the keyboard; a lookup ends it, so that what it shows is not under the keyboard.
    @FocusState private var isAddressFocused: Bool
    @State private var scanning = false

    private let choose: ((ServerAddress, Instance) -> Void)?
    private let signIn: ((ServerAddress) -> Void)?
    private let signingIn: String?
    private let initial: Bool
    private let accounts: [SignedInAccount]
    private let switchTo: ((SignedInAccount) -> Void)?

    /// The screen of `model`; with `choose`, a server that was looked up can be chosen to read, and with `signIn`,
    /// signed in to. `signingIn` is the host being signed in to, while a sign-in runs.
    public init(
        model: ServerLookupModel,
        choose: ((ServerAddress, Instance) -> Void)? = nil,
        signIn: ((ServerAddress) -> Void)? = nil,
        signingIn: String? = nil,
        initial: Bool = false,
        accounts: [SignedInAccount] = [],
        switchTo: ((SignedInAccount) -> Void)? = nil
    ) {
        self.model = model
        self.choose = choose
        self.signIn = signIn
        self.signingIn = signingIn
        self.initial = initial
        self.accounts = accounts
        self.switchTo = switchTo
    }

    public var body: some View {
        AlignedForm {
            if model.loginLink == nil {
                Section {
                    Button {
                        isAddressFocused = false
                        scanning = true
                    } label: {
                        Label("Scan QR Code", systemImage: "qrcode.viewfinder")
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .buttonStyle(.borderedProminent)
                    .listRowBackground(Color.clear)
                }
            }
            Section {
                HStack {
                    TextField("Server address", text: $model.address, prompt: Text(verbatim: "example.social"))
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .accessibilityLabel(Text("Server address"))
                        .focused($isAddressFocused)
                        .submitLabel(.go)
                        .onSubmit(lookUp)
                    if !model.address.isEmpty {
                        Button {
                            model.address = ""
                            isAddressFocused = true
                        } label: {
                            Label("Clear", systemImage: "xmark.circle.fill")
                                .labelStyle(.iconOnly)
                                .foregroundStyle(.tertiary)
                        }
                        .buttonStyle(.borderless)
                    }
                }
                if model.loginLink == nil {
                    Button("Look up", action: lookUp)
                        .disabled(!model.canLookUp)
                }
            } header: {
                Text("Server address")
            } footer: {
                if model.state == .invalidAddress {
                    Text(Self.invalidAddressMessage)
                        .foregroundStyle(.red)
                } else if model.state == .idle, model.loginLink == nil {
                    Text(
                        "Enter your server address or paste a sign-in link. You can also browse public timelines as a guest."
                    )
                }
            }
            ServerLookupResult(state: model.state, tryAgain: tryAgain)
            if let link = model.loginLink {
                Section {
                    HandleText(address: link.address.origin.absoluteString)
                    if let username = link.username {
                        LabeledContent("Suggested username") { HandleText(address: "@" + username) }
                    }
                    if let account = link.signedInAccount(in: accounts), let switchTo {
                        Button("Switch Account") { switchTo(account) }
                    } else {
                        signInButton(link.address)
                    }
                } header: {
                    Text("Confirm server")
                } footer: {
                    if link.signedInAccount(in: accounts) != nil {
                        Text("You’re already signed in to this account on this device.")
                    } else if link.username != nil {
                        Text(
                            "The username is a suggestion from the link. Check the server before signing in with your email."
                        )
                    } else {
                        Text("Check the server address before signing in.")
                    }
                }
                .id(link)
            } else if let server = model.loadedServer {
                if signIn != nil {
                    Section {
                        signInButton(server.address)
                    } footer: {
                        if server.instance.publicTimelinesForReaders.isEmpty {
                            Text("This server requires sign-in to read timelines.")
                        } else {
                            Text("Sign in with your account on this server, on the server's own page.")
                        }
                    }
                }
                if let choose, !server.instance.publicTimelinesForReaders.isEmpty {
                    Section {
                        Button("Browse as Guest") { choose(server.address, server.instance) }
                    } footer: {
                        Text("Read the public timelines this server offers, without signing in.")
                    }
                }
            }
        }
        .disabled(signingIn != nil)
        .fullScreenCover(isPresented: $scanning) {
            LoginScanner { payload in scanning && model.acceptScan(payload) }
        }
        .navigationTitle("Choose a server")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !initial || model.loginLink != nil {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", role: .cancel) {
                        if initial { model.address = "" } else { dismiss() }
                    }
                }
            }
        }
        .task {
            guard model.state == .idle, model.loginLink == nil else { return }
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled, !scanning, model.state == .idle, model.loginLink == nil else { return }
            isAddressFocused = true
        }
        .onChange(of: model.loginLink) {
            if model.loginLink != nil { scanning = false }
            isAddressFocused = model.loginLink == nil && model.address.isEmpty
        }
        .onChange(of: model.state) { _, state in
            if state == .invalidAddress {
                AccessibilityNotification.Announcement(String(localized: Self.invalidAddressMessage)).post()
            }
        }
    }

    private static let invalidAddressMessage: LocalizedStringResource =
        "Enter a server address such as example.social."

    @ViewBuilder private func signInButton(_ address: ServerAddress) -> some View {
        if let signingIn {
            HStack(spacing: 12) {
                ProgressView()
                Text("Signing in to \(signingIn)…").foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
        } else if let signIn {
            Button("Sign In") { signIn(address) }
        }
    }

    private func lookUp() {
        isAddressFocused = false
        Task { await model.lookUp() }
    }

    private func tryAgain() {
        isAddressFocused = false
        Task { await model.tryAgain() }
    }
}

/// What a lookup shows below the address: its progress, the instance, or why it failed.
private struct ServerLookupResult: View {
    let state: ServerLookupModel.State
    let tryAgain: () -> Void

    var body: some View {
        switch state {
        case .idle, .invalidAddress:
            EmptyView()
        case .loading(let host):
            Section {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("Looking up \(host)…")
                        .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
            }
        case .loaded(let host, let instance):
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(instance.name)
                        .font(.headline)
                        .accessibilityAddTraits(.isHeader)
                    if let shortDescription = instance.shortDescription {
                        Text(shortDescription)
                    }
                    Text(host)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 4)
            }
        case .failed(let host, let error):
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Could not reach \(host).")
                        .font(.headline)
                    Text(error.reason)
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 4)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text("Could not reach \(host). \(error.reason)"))
                Button("Try again", action: tryAgain)
            }
        }
    }
}

extension InstanceLookupError {
    /// Why the lookup failed, in plain words.
    fileprivate var reason: String {
        switch self {
        case .unreachable: String(localized: "Check the address and your connection.")
        case .notMycroblog: String(localized: "This is not a mycroblog server.")
        case .problem(let title, _): title
        }
    }
}

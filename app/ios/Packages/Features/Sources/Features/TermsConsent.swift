import Foundation
import SwiftUI

/// The agreement to the terms of use and the privacy policy, which a sign-in needs. The device remembers it, so that it
/// is asked once.
struct TermsConsent {
    struct Request: Identifiable, Equatable {
        let origin: URL
        var id: URL { origin }
    }

    private static let key = "terms.agreed"
    private let defaults: UserDefaults
    /// The sign-in that waits for the answer.
    var request: Request?
    private var agreed: Request?

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    /// Whether signing in to `origin` can start now. Otherwise it waits for the answer.
    mutating func allowsSignIn(to origin: URL) -> Bool {
        guard !defaults.bool(forKey: Self.key) else { return true }
        request = Request(origin: origin)
        return false
    }

    mutating func agree() {
        defaults.set(true, forKey: Self.key)
        agreed = request
        request = nil
    }

    /// The server to go on to once the question has closed, or nil when the reader did not agree.
    mutating func closed() -> URL? {
        defer { agreed = nil }
        return agreed?.origin
    }
}

/// Asks to agree before a sign-in. Reading without an account does not come here.
struct TermsScreen: View {
    let agree: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            AlignedForm {
                Section {
                    Text(
                        "Abuse and objectionable content are not tolerated. The terms of use say what may not be posted, and you can report and block it in the app. The privacy policy says what happens to your data."
                    )
                }
                Section {
                    Link("Terms of use", destination: ProjectPage.terms)
                    Link("Privacy policy", destination: ProjectPage.privacy)
                }
                Section {
                    Button(action: agree) {
                        Text("Agree and Continue").frame(maxWidth: .infinity, minHeight: 32)
                    }
                    .buttonStyle(.borderedProminent)
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("agree-to-terms")
                } footer: {
                    Text("By continuing, you agree to the terms of use and the privacy policy.")
                }
            }
            .navigationTitle("Before You Sign In")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", role: .cancel) { dismiss() }
                }
            }
        }
        .opensLinksInAppBrowser()
    }
}

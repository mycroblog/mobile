import Foundation
import SwiftUI

/// The pages of the project about the apps, in the language of the browser, and where to write to.
enum ProjectPage {
    static let terms = page("terms")
    static let privacy = page("privacy")
    static let childSafety = page("child-safety")
    static let contact = "hello@mycroblog.dev"

    private static func page(_ name: String) -> URL { URL(string: "https://mobile.mycroblog.dev/" + name)! }
}

/// What the app is and what it promises, for everyone who opens its settings.
struct AboutApp: View {
    var body: some View {
        AlignedList {
            Section {
                LabeledContent("Version") { Text(verbatim: Self.version(of: .main)) }
                    .textSelection(.enabled)
            }
            Section("Policies") {
                Link("Terms of use", destination: ProjectPage.terms).menuRowSeparator()
                Link("Privacy policy", destination: ProjectPage.privacy).menuRowSeparator()
                Link("Child safety standards", destination: ProjectPage.childSafety).menuRowSeparator()
            }
            Section {
                Link("Send Feedback", destination: URL(string: "mailto:" + ProjectPage.contact)!)
            } footer: {
                // For a device without an app for mail.
                Text(verbatim: ProjectPage.contact).textSelection(.enabled)
            }
        }
        .navigationTitle("About mycroblog")
        .navigationBarTitleDisplayMode(.inline)
        .opensLinksInAppBrowser()
    }

    /// The version of the store and the number of the build, as "1.0 (12)".
    static func version(of bundle: Bundle) -> String {
        let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "–"
        guard let build = bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String else { return version }
        return "\(version) (\(build))"
    }
}

import Domain
import Observation
import SwiftUI
import UIKit

extension EnvironmentValues {
    @Entry var displayOptions = DisplayOptions()
    @Entry var reduceAppMotion = false
}

extension Notification.Name {
    static let displaySettingsChanged = Notification.Name("mycroblog.displaySettingsChanged")
}

/// What each account last chose on its server for how timelines read, so that a start and a failed request keep it.
/// One instance per ReaderSession, whose windows see a change at once.
@Observable final class DisplayPreferences {
    @ObservationIgnored private let defaults: UserDefaults
    private var saved: [String: DisplayOptions]
    private static let key = "display.options"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        saved =
            defaults.data(forKey: Self.key).flatMap {
                try? JSONDecoder().decode([String: DisplayOptions].self, from: $0)
            } ?? [:]
    }

    subscript(context: ReaderContext) -> DisplayOptions? {
        get { saved[context.key] }
        set {
            guard saved[context.key] != newValue else { return }
            saved[context.key] = newValue
            defaults.set(try? JSONEncoder().encode(saved), forKey: Self.key)
        }
    }
}

/// Whether the lists of posts show their posts without the row of actions, on this device (#246).
enum CompactPosts {
    static let key = "display.compactPosts"
}

/// How large the images, GIFs and videos of a post are drawn, on this device (#262).
enum PictureSize: String {
    /// As wide as the post.
    case large
    /// A small tile each, in one row.
    case small

    static let key = "display.pictureSize"
}

struct DisplaySettings: View {
    @AppStorage("display.scheme") private var scheme = "system"
    @AppStorage("display.motion") private var motion = "system"
    @AppStorage(TextSize.key, store: TextSize.defaults) private var textSize = TextSize.system
    @AppStorage(CompactPosts.key) private var compactPosts = false
    @AppStorage(PictureSize.key) private var pictureSize = PictureSize.large

    var body: some View {
        Section("On This Device") {
            if let settings = URL(string: UIApplication.openSettingsURLString) {
                Link(destination: settings) {
                    Label("App Language in iOS Settings", systemImage: "globe")
                }.menuRowSeparator()
            }
            AppIconSetting().menuRowSeparator()
            Picker("Text Size", selection: $textSize) {
                Text("System").tag(TextSize.system)
                Text("Small").tag(TextSize.small)
                Text("Standard").tag(TextSize.standard)
                Text("Large").tag(TextSize.large)
                Text("Extra Large").tag(TextSize.extraLarge)
            }.menuRowSeparator()
            SamplePost().menuRowSeparator()
            Toggle(isOn: $compactPosts) {
                Text("Compact Posts")
                Text("Posts show without their row of actions. Swipe a post, or touch and hold it, to reach them.")
            }
            .accessibilityIdentifier("compact-posts")
            .menuRowSeparator()
            Picker("Images and Videos in Posts", selection: $pictureSize) {
                Text("Large").tag(PictureSize.large)
                Text("Small").tag(PictureSize.small)
            }
            .accessibilityIdentifier("picture-size")
            .menuRowSeparator()
            Picker("Appearance", selection: $scheme) {
                Text("System").tag("system")
                Text("Light").tag("light")
                Text("Dark").tag("dark")
            }.menuRowSeparator()
            Picker("Motion", selection: $motion) {
                Text("System").tag("system")
                Text("Reduce").tag("reduce")
                Text("Allow").tag("allow")
            }.menuRowSeparator()
        }
    }
}

/// A post in the chosen text size, as a timeline shows it.
private struct SamplePost: View {
    @State private var createdAt = Date.now

    var body: some View {
        let text = String(localized: "Posts look like this at the text size you choose.")
        PostView(
            item: TimelineItem(
                id: "sample",
                post: Post(
                    id: "sample", accountID: "sample", createdAt: createdAt,
                    content: [ContentBlock(kind: .paragraph, runs: [ContentRun(content: .text(text))])],
                    counts: PostCounts(replies: 1, boosts: 2, favourites: 3)),
                author: Account(
                    id: "sample", displayName: [ContentRun(content: .text("mycroblog"))], handle: "@mycroblog",
                    avatar: nil)),
            isContentOpen: false, isMediaShown: false, toggleContent: {}, toggleMedia: {}
        )
        // Nobody wrote it, so there is nothing to open or to answer.
        .environment(\.socialModel, nil)
        .allowsHitTesting(false)
    }
}

struct ReaderDisplay: ViewModifier {
    let account: SignedInAccount?
    let session: ReaderSession
    @AppStorage("display.scheme") private var scheme = "system"
    @AppStorage("display.motion") private var motion = "system"
    @AppStorage(CompactPosts.key) private var compactPosts = false
    @AppStorage(PictureSize.key) private var pictureSize = PictureSize.large
    @AppStorage(TextSize.key, store: TextSize.defaults) private var textSize = TextSize.system
    @Environment(\.accessibilityReduceMotion) private var systemMotion
    @Environment(\.scenePhase) private var phase
    @State private var refresh = 0

    private var reduce: Bool { motion == "reduce" || (motion == "system" && systemMotion) }

    func body(content: Content) -> some View {
        let active = account.flatMap { session.displayPreferences[$0.context] } ?? DisplayOptions()
        content
            .preferredColorScheme(scheme == "light" ? .light : scheme == "dark" ? .dark : nil)
            .onChange(of: textSize, initial: true) {
                for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
                    textSize.apply(to: scene)
                }
            }
            .environment(\.reduceAppMotion, reduce)
            .environment(\.compactPosts, compactPosts)
            .environment(\.pictureSize, pictureSize)
            .environment(\.displayOptions, active)
            .environment(\.timeZone, active.zone.flatMap(TimeZone.init(identifier:)) ?? .autoupdatingCurrent)
            // With motion reduced in the system, the screens change as the system changes them. It does not know of the
            // setting of the app.
            .transaction {
                if motion == "reduce", !systemMotion {
                    $0.animation = nil
                    $0.disablesAnimations = true
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: .displaySettingsChanged)) { _ in refresh += 1 }
            .onChange(of: phase.isOnScreen) { _, onScreen in if onScreen { refresh += 1 } }
            .task(id: (account?.id ?? "") + "/\(refresh)") {
                guard let account, let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                else { return }
                if let preferences = try? await tools.preferences(), session.account(of: account.context) != nil {
                    session.displayPreferences[account.context] = preferences.display
                }
            }
    }
}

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

struct DisplaySettings: View {
    @AppStorage("display.scheme") private var scheme = "system"
    @AppStorage("display.motion") private var motion = "system"

    var body: some View {
        Section("On This Device") {
            if let settings = URL(string: UIApplication.openSettingsURLString) {
                Link(destination: settings) {
                    Label("App Language in iOS Settings", systemImage: "globe")
                }.menuRowSeparator()
            }
            AppIconSetting().menuRowSeparator()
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

struct ReaderDisplay: ViewModifier {
    let account: SignedInAccount?
    let session: ReaderSession
    @AppStorage("display.scheme") private var scheme = "system"
    @AppStorage("display.motion") private var motion = "system"
    @Environment(\.accessibilityReduceMotion) private var systemMotion
    @Environment(\.scenePhase) private var phase
    @State private var refresh = 0

    private var reduce: Bool { motion == "reduce" || (motion == "system" && systemMotion) }

    func body(content: Content) -> some View {
        let active = account.flatMap { session.displayPreferences[$0.context] } ?? DisplayOptions()
        content
            .preferredColorScheme(scheme == "light" ? .light : scheme == "dark" ? .dark : nil)
            .environment(\.reduceAppMotion, reduce)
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

import Domain
import SwiftUI
import UIKit

extension EnvironmentValues {
    @Entry var displayOptions = DisplayOptions()
    @Entry var reduceAppMotion = false
}

extension Notification.Name {
    static let displaySettingsChanged = Notification.Name("mycroblog.displaySettingsChanged")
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
    @State private var owner: ReaderContext?
    @State private var options = DisplayOptions()
    @State private var refresh = 0

    private var reduce: Bool { motion == "reduce" || (motion == "system" && systemMotion) }

    func body(content: Content) -> some View {
        let active = account?.context == owner ? options : DisplayOptions()
        content
            .preferredColorScheme(scheme == "light" ? .light : scheme == "dark" ? .dark : nil)
            .environment(\.reduceAppMotion, reduce)
            .environment(\.displayOptions, active)
            .environment(\.timeZone, active.zone.flatMap(TimeZone.init(identifier:)) ?? .autoupdatingCurrent)
            .transaction {
                if reduce {
                    $0.animation = nil
                    $0.disablesAnimations = true
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: .displaySettingsChanged)) { _ in refresh += 1 }
            .onChange(of: phase) { _, value in if value == .active { refresh += 1 } }
            .task(id: (account?.id ?? "") + "/\(refresh)") {
                guard let account, let tools = (session.accountManager as? any AccountToolAccess)?.tools(for: account)
                else {
                    owner = nil
                    options = DisplayOptions()
                    return
                }
                let page = try? await tools.page(.publishing, cursor: nil)
                if let value = page?.options, !Task.isCancelled {
                    owner = account.context
                    options = value
                }
            }
    }
}

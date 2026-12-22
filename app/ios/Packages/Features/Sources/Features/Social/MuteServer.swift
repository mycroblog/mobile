import Domain
import SwiftUI

extension Account {
    /// The other server that the account is on, or nil for one of the reader's own.
    var server: String? {
        guard let handle = handle?.dropFirst(), let separator = handle.lastIndex(of: "@") else { return nil }
        let server = String(handle[handle.index(after: separator)...])
        return server.isEmpty ? nil : server
    }
}

extension SocialModel {
    var mutesServers: Bool { client is any AccountTools }
}

// Keep presentation on the enclosing screen when the actions menu closes.
struct MuteServerConfirmation: ViewModifier {
    let model: SocialModel
    @Binding var host: String?
    @State private var failed = false

    func body(content: Content) -> some View {
        let visible = Binding(get: { host != nil }, set: { if !$0 { host = nil } })
        let server = host ?? ""
        content
            .confirmationDialog(
                "Mute \(server) and its subdomains?", isPresented: visible, titleVisibility: .visible
            ) {
                Button("Mute Server", role: .destructive) {
                    guard let tools = model.client as? any AccountTools, !server.isEmpty else { return }
                    Task {
                        do {
                            _ = try await tools.muteDomain(server)
                            await model.changed(.relationship)
                        } catch { failed = true }
                    }
                }
            }
            .alert("Could Not Mute Server", isPresented: $failed) { Button("OK") {} }
    }
}

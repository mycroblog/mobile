import Domain
import SwiftUI

extension SocialModel {
    var mutesServers: Bool { client is any AccountTools }

    @discardableResult
    func muteServer(_ domain: String, with tools: any AccountTools) async throws -> MutedDomain {
        let muted = try await tools.muteDomain(domain)
        try? await feeds?.save([SocialRecord(id: muted.domain, value: muted)], as: .mutedServers, replacing: false)
        await changed(.audience)
        return muted
    }

    func unmuteServer(_ domain: String, with tools: any AccountTools) async throws {
        try await tools.unmuteDomain(domain)
        try? await feeds?.forget(.mutedServers, id: domain)
        await changed(.audience)
    }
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
                            try await model.muteServer(server, with: tools)
                        } catch { failed = true }
                    }
                }
            }
            .alert("Could Not Mute Server", isPresented: $failed) { Button("OK") {} }
    }
}

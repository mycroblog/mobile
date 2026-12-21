import Domain
import SwiftUI

struct MuteServerButton: View {
    let model: SocialModel
    let account: Account
    @Binding var host: String?

    var body: some View {
        if let handle = account.handle?.dropFirst(), let separator = handle.lastIndex(of: "@"),
            model.client is any AccountTools
        {
            let server = String(handle[handle.index(after: separator)...])
            if !server.isEmpty {
                Button("Mute Server", systemImage: "speaker.slash") { host = server }
            }
        }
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
                            try await tools.apply(.domains, target: "", action: .mute, input: server)
                            await model.changed(.relationship)
                        } catch { failed = true }
                    }
                }
            }
            .alert("Could Not Mute Server", isPresented: $failed) { Button("OK") {} }
    }
}

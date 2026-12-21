import Domain
import SwiftUI

struct ServerProfileSections: View {
    let load: () async throws -> AccountToolPage
    @State private var server: ServerProfile?
    @State private var failure: String?
    @State private var attempt = 0

    var body: some View {
        Group {
            if let server {
                profile(server)
            } else if let failure {
                SocialFailure(message: failure) { attempt += 1 }
            } else {
                ProgressView()
            }
        }
        .task(id: attempt) {
            guard server == nil else { return }
            failure = nil
            do {
                guard let profile = try await load().about else { throw TimelineLoadError.invalidAnswer }
                try Task.checkCancellation()
                server = profile
            } catch {
                if !Task.isCancelled { failure = socialError(error) }
            }
        }
    }

    @ViewBuilder private func profile(_ server: ServerProfile) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                if let url = server.image {
                    AsyncImage(url: url) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFit()
                                .clipShape(.rect(cornerRadius: 12))
                                .accessibilityLabel(Text(verbatim: server.imageAlt ?? ""))
                                .accessibilityHidden(server.imageAlt?.isEmpty != false)
                        }
                    }
                }
                Text(verbatim: server.name).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Text(verbatim: server.domain).foregroundStyle(.secondary)
                if let text = server.introduction, !text.isEmpty {
                    Text(verbatim: text).padding(.top, 4)
                }
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 16) { statistics(server) }.fixedSize()
                    VStack(alignment: .leading) { statistics(server) }
                }.font(.subheadline).foregroundStyle(.secondary)
            }
            .padding(.vertical, 6)
            .textSelection(.enabled)
        }
        if let closure = server.closure {
            Section {
                Label("Server closure", systemImage: "exclamationmark.triangle").foregroundStyle(.red)
                if let message = closure.message { Text(verbatim: message) }
                LabeledContent("Service ends") { Text(closure.closesAt.formatted()) }
                LabeledContent("Export deadline") { Text(closure.exportUntil.formatted()) }
            }
        }
        if !server.rules.isEmpty {
            Section("Server rules") {
                ForEach(server.rules.indices, id: \.self) { index in
                    let rule = server.rules[index]
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text((index + 1).formatted()).monospacedDigit().foregroundStyle(.tint)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(verbatim: rule.text).font(.headline)
                            if let hint = rule.hint, !hint.isEmpty {
                                Text(verbatim: hint).foregroundStyle(.secondary)
                            }
                        }
                    }
                    .textSelection(.enabled)
                    .accessibilityElement(children: .combine)
                    .menuRowSeparator()
                }
            }
        }
        if server.contact != nil || server.email != nil {
            Section("Contact the operators") {
                if let account = server.contact { Text(verbatim: "@" + account).textSelection(.enabled) }
                if let email = server.email { Text(verbatim: email).textSelection(.enabled) }
            }
        }
        if server.terms != nil || server.privacy != nil || server.commerce != nil {
            Section("Policies") {
                if let url = server.terms { Link("Terms of service", destination: url) }
                if let url = server.privacy { Link("Privacy policy", destination: url) }
                if let url = server.commerce { Link("Commercial disclosure", destination: url) }
            }
        }
        Section {
            if let url = server.status { Link("Service status", destination: url) }
            if let url = server.source { Link("Source code", destination: url) }
            LabeledContent("Software version") { Text(verbatim: server.version) }
        }
    }

    @ViewBuilder private func statistics(_ server: ServerProfile) -> some View {
        if let count = server.members { Text("Members (\(count))") }
        if let date = server.startedAt { Text("Started \(date.formatted(date: .abbreviated, time: .omitted))") }
    }
}

import SwiftUI

/// The end of a list of pages. While it is on screen and an older page exists it loads that page by itself; a page
/// that failed waits for Try Again.
struct OlderPages: View {
    let hasOlder: Bool
    let loading: Bool
    let failure: String?
    /// Changes with every page that arrives, so that a page that adds no visible row is followed by the next one.
    let page: AnyHashable
    let load: () async -> Void

    private struct Request: Hashable {
        let page: AnyHashable
        let ready: Bool
    }

    var body: some View {
        Group {
            if let failure {
                VStack(spacing: 8) {
                    Text(verbatim: failure).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Try Again") { Task { await load() } }.buttonStyle(.bordered)
                }
            } else if hasOlder || loading {
                ProgressView()
                    .task(id: Request(page: page, ready: hasOlder && !loading)) {
                        // The work belongs to the list, not to this row, which leaves the screen as soon as a page comes.
                        if hasOlder, !loading { Task { await load() } }
                    }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .listRowSeparator(.hidden)
    }
}

/// A screen that has nothing to show because its first load failed.
struct FailureView: View {
    let message: String
    let retry: () async -> Void

    var body: some View {
        ContentUnavailableView {
            Label("Could Not Load", systemImage: "exclamationmark.triangle")
        } description: {
            Text(verbatim: message)
        } actions: {
            Button("Try Again") { Task { await retry() } }.buttonStyle(.borderedProminent)
        }
    }
}

extension View {
    /// Guards a form in a sheet: a swipe cannot close it while it is `sending` or holds `changed` input. The Cancel
    /// button sets `asking` when there is input to lose, and this asks before `discard`.
    func discardGuard(
        changed: Bool, sending: Bool, asking: Binding<Bool>, discard: @escaping () -> Void
    ) -> some View {
        interactiveDismissDisabled(changed || sending)
            .confirmationDialog("Discard Your Changes?", isPresented: asking, titleVisibility: .visible) {
                Button("Discard Changes", role: .destructive, action: discard)
                Button("Keep Editing", role: .cancel) {}
            }
    }
}

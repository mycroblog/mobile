import SwiftUI

/// The end of a list of pages. While it is on screen and an older page exists it loads that page by itself; a page
/// that failed waits for Try Again.
struct OlderPages: View {
    let hasOlder: Bool
    let loading: Bool
    let failure: String?
    /// When the server allows trying a failed page again, or nil when it does at once.
    var retryAt: Date?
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
                    RetryButton(retryAt: retryAt) { Task { await load() } }.buttonStyle(.bordered)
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

/// Where the state of a list stands: nothing in it, not loaded yet, or not readable.
enum ListStatePlace {
    /// In the middle of the list, which has nothing else.
    case whole
    /// In the middle of what is left below a filter or a few rows.
    case below
    /// Right after a longer header, which leaves no room to count on.
    case inline

    /// The part of the height of the list that it takes at least.
    fileprivate var share: CGFloat {
        switch self {
        case .whole: 0.85
        case .below: 0.6
        case .inline: 0
        }
    }
}

extension View {
    /// Shows this as the state of a whole list, in place of its rows. It looks the same in every kind of list: at the
    /// same height, without a line and without the card of a grouped list. A section inside a form says that it is
    /// empty with a line of secondary text instead.
    func listState(_ place: ListStatePlace = .whole) -> some View { modifier(ListState(place: place)) }

    /// A filter above the rows of a list, without a line and without the card of a grouped list.
    func listFilter() -> some View {
        listRowSeparator(.hidden).listRowBackground(Color.clear)
    }
}

/// The height of what shows of a list. Only the state of the list reads it: it changes with every step of a scroll that
/// collapses the title of the screen, and must not make the rows again.
@Observable
final class ListHeight {
    var value: CGFloat = 0
}

extension EnvironmentValues {
    @Entry var listHeight: ListHeight?
}

private struct ListState: ViewModifier {
    let place: ListStatePlace
    @Environment(\.listHeight) private var list
    /// A list of posts tells its height with this instead.
    @Environment(\.visibleHeight) private var visibleHeight

    func body(content: Content) -> some View {
        let height = list?.value ?? (visibleHeight.isFinite ? visibleHeight : 0)
        content
            // Text that needs more room than this makes the row taller.
            .frame(maxWidth: .infinity, minHeight: height * place.share)
            .listRowSeparator(.hidden)
            .listRowBackground(Color.clear)
    }
}

/// What a list says that holds nothing, and the way on when there is one.
struct EmptyList: View {
    let title: LocalizedStringKey
    let symbol: String
    var message: LocalizedStringKey?
    var place = ListStatePlace.whole

    var body: some View {
        ContentUnavailableView {
            Label(title, systemImage: symbol)
        } description: {
            if let message { Text(message) }
        }
        .listState(place)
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

/// "Try Again", disabled with the time left until the rate limit allows it.
struct RetryButton: View {
    let retryAt: Date?
    var title: LocalizedStringKey = "Try Again"
    let retry: () -> Void

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let waiting = retryAt.map { $0 > context.date } ?? false
            Button(action: retry) {
                if waiting, let retryAt {
                    Text("Try Again in \(Text(retryAt, style: .timer))")
                } else {
                    Text(title)
                }
            }
            .disabled(waiting)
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

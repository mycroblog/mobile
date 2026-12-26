import Domain
import SwiftUI

/// Finds accounts while a name is typed. The same text can be searched again after a failure.
@Observable
final class PeopleSearch {
    var text = ""
    private(set) var results: [Account] = []
    private(set) var loading = false
    private(set) var error: String?
    /// The text that `results` answer.
    private(set) var answered = ""
    private var attempt = 0

    struct Request: Hashable {
        let text: String
        let attempt: Int
    }

    var request: Request {
        Request(text: text.trimmingCharacters(in: .whitespacesAndNewlines), attempt: attempt)
    }

    func retry() { attempt += 1 }

    /// Answers `request`; a newer one cancels it.
    func run(after pause: Duration = .milliseconds(300), find: (String) async throws -> [Account]) async {
        let term = request.text
        error = nil
        guard !term.isEmpty else {
            results = []
            answered = ""
            loading = false
            return
        }
        loading = true
        do {
            try await Task.sleep(for: pause)
            let found = try await find(term)
            guard !Task.isCancelled else { return }
            results = found
            answered = term
        } catch {
            guard !Task.isCancelled else { return }
            results = []
            answered = ""
            self.error = socialError(error)
        }
        loading = false
    }
}

/// The answer to a search for people: its rows, or why there are none.
struct PeopleSearchResults<Row: View>: View {
    let search: PeopleSearch
    @ViewBuilder let row: (Account) -> Row

    var body: some View {
        if let error = search.error {
            SocialFailure(message: error) { search.retry() }
        } else if search.results.isEmpty, !search.answered.isEmpty, !search.loading {
            ContentUnavailableView.search(text: search.answered).listState(.below)
        }
        ForEach(search.results) { row($0) }
        if search.loading, search.results.isEmpty {
            ProgressView().listState(.below)
        }
    }
}

import Domain
import Observation

/// A single server's picker and its incoming reactions share one catalogue.
@MainActor @Observable
final class EmojiCatalog {
    private(set) var items: [ComposerEmoji] = []
    private(set) var failed = false
    private var images: [String: CustomEmoji] = [:]
    @ObservationIgnored private var loaded = false
    @ObservationIgnored private var loading = false

    func load(from source: any ServerEmojiSource) async {
        guard !loaded, !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let values = try await source.composerEmojis()
            var index = [String: CustomEmoji]()
            for item in values { index[item.code] = item.custom }
            images = index
            items = values
            loaded = true
            failed = false
        } catch {
            failed = true
        }
    }

    subscript(code: String) -> CustomEmoji? { images[code] }
}

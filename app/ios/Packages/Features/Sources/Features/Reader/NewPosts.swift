/// Which posts of a timeline are new above the reader: those over the newest one that the reader has reached. A pull to
/// refresh asks for all of them, once the list holds what it read.
struct NewPosts: Equatable {
    /// The newest post that the reader has reached.
    private(set) var reached: String?
    private var pull: Pull?

    private struct Pull: Equatable {
        let from: String?
        let newest: String
    }

    func waiting(in ids: [String]) -> Int { ids.firstIndex { $0 == reached } ?? 0 }

    /// The reader is at the newest of `ids`.
    mutating func reach(_ ids: [String]) { reached = ids.first }

    /// The list changed to `ids`, whose newest posts the reader sees at once when they `follow` them.
    mutating func change(to ids: [String], follow: Bool) {
        if follow || !ids.contains(where: { $0 == reached }) { reach(ids) }
    }

    /// A pull of the list that began with `first` read the timeline up to `newest`.
    mutating func pulled(from first: String?, to newest: String?) {
        pull = newest.map { Pull(from: first, newest: $0) }
    }

    /// The post that the list began with when it was pulled, once `ids` hold what the pull read.
    mutating func settle(in ids: [String]) -> String? {
        guard let pull, ids.contains(pull.newest) else { return nil }
        self.pull = nil
        return pull.from
    }
}

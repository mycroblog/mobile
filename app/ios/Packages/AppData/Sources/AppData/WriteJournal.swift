// What was written to the store while requests were on their way. Nothing waits for a request: each answer is held
// against the journal when it is written, so that it never takes the place of something newer.
import API
import Domain
import Synchronization

/// The journal lives as long as the requests it is for: without one on its way it is empty.
final class WriteJournal: Sendable {
    /// What of a reader is written on its own.
    enum Part: Hashable, Sendable {
        case post(String)
        case account(String)
        case notification(String)
        case marker
        /// The order of the list with this name.
        case order(String)
        /// Whether, and with what, an entry is in the list with this name.
        case entry(String, String)
    }

    private struct Key: Hashable {
        let context: String
        let part: Part
    }

    private struct State {
        var clock = 0
        var open = Set<Int>()
        /// What events and the reader's own actions wrote, and when.
        var written: [Key: Int] = [:]
        var removed: [Key: Int] = [:]
        /// What an answer wrote, and when it was asked for.
        var answered: [Key: Int] = [:]
        var holds: [Key: Hold] = [:]
        /// The reader's own posts that no answer had yet, and when they came.
        var own: [Key: [String: Int]] = [:]
    }

    /// What a stream brought for a list that has not caught up with it.
    struct Held: Sendable {
        let id: String
        let arrived: Int
        let notification: ServerNotification?
    }

    private struct Hold {
        let since: Int
        var entries: [Held] = []
    }

    private let state = Mutex(State())

    /// Runs `operation`, which makes a request and writes its answer, with the time at which it asked.
    func asking<Value: Sendable>(_ operation: (Int) async throws -> Value) async rethrows -> Value {
        let asked = state.withLock { state in
            state.clock += 1
            state.open.insert(state.clock)
            return state.clock
        }
        defer {
            state.withLock { state in
                state.open.remove(asked)
                guard state.open.isEmpty else { return }
                state.written = [:]
                state.removed = [:]
                state.answered = [:]
            }
        }
        return try await operation(asked)
    }

    func wrote(_ part: Part, in context: ReaderContext) {
        state.withLock { state in
            guard !state.open.isEmpty else { return }
            let key = Key(context: context.key, part: part)
            state.clock += 1
            state.written[key] = state.clock
            state.removed[key] = nil
        }
    }

    func removed(_ part: Part, in context: ReaderContext) {
        state.withLock { state in
            guard !state.open.isEmpty else { return }
            let key = Key(context: context.key, part: part)
            state.clock += 1
            state.removed[key] = state.clock
            state.written[key] = nil
        }
    }

    func answered(_ part: Part, asked: Int, in context: ReaderContext) {
        state.withLock { $0.answered[Key(context: context.key, part: part), default: 0] = asked }
    }

    /// Whether an event or an action wrote or removed `part` after `asked`.
    func isChanged(_ part: Part, since asked: Int, in context: ReaderContext) -> Bool {
        let key = Key(context: context.key, part: part)
        return state.withLock { max($0.written[key] ?? 0, $0.removed[key] ?? 0) > asked }
    }

    func isRemoved(_ part: Part, since asked: Int, in context: ReaderContext) -> Bool {
        state.withLock { $0.removed[Key(context: context.key, part: part)] ?? 0 > asked }
    }

    /// Whether the store holds something newer of `part` than an answer asked for at `asked`.
    func isNewer(_ part: Part, than asked: Int, in context: ReaderContext) -> Bool {
        isChanged(part, since: asked, in: context)
            || state.withLock { $0.answered[Key(context: context.key, part: part)] ?? 0 > asked }
    }

    /// Keeps what comes for the list `name` out of it until it is read again: between the two lies what was missed while
    /// no stream was open, and the list has no gaps. It returns the name of this hold.
    func hold(_ name: String, in context: ReaderContext) -> Int {
        state.withLock { state in
            state.clock += 1
            state.holds[Key(context: context.key, part: .order(name))] = Hold(since: state.clock)
            return state.clock
        }
    }

    /// Whether the list `name` is on hold, which then keeps the entry.
    func holds(
        _ id: String, notification: ServerNotification? = nil, for name: String, in context: ReaderContext
    ) -> Bool {
        let key = Key(context: context.key, part: .order(name))
        return state.withLock { state in
            guard var hold = state.holds[key] else { return false }
            state.clock += 1
            hold.entries.removeAll { $0.id == id }
            hold.entries.append(Held(id: id, arrived: state.clock, notification: notification))
            state.holds[key] = hold
            return true
        }
    }

    /// Ends the hold of the list `name` that began before `asked`, and returns what came after it, newest first: the
    /// answer to that request has the rest.
    func release(_ name: String, asked: Int, in context: ReaderContext) -> [Held] {
        let key = Key(context: context.key, part: .order(name))
        return state.withLock { state in
            guard let hold = state.holds[key], hold.since < asked else { return [] }
            state.holds[key] = nil
            return hold.entries.filter { $0.arrived > asked }.reversed()
        }
    }

    /// Notes that the reader's own post `id` went on top of the list `name`, whatever was missed below it.
    func addedOwn(_ id: String, to name: String, in context: ReaderContext) {
        state.withLock { state in
            state.clock += 1
            state.own[Key(context: context.key, part: .order(name)), default: [:]][id] = state.clock
        }
    }

    /// The reader's own posts in the list `name` that say nothing about what is below them.
    func ownPosts(in name: String, of context: ReaderContext) -> Set<String> {
        state.withLock { Set($0.own[Key(context: context.key, part: .order(name))]?.keys.map(\.self) ?? []) }
    }

    /// Forgets those that came before `asked`, whose answer was written.
    func joinOwn(to name: String, asked: Int, in context: ReaderContext) {
        let key = Key(context: context.key, part: .order(name))
        state.withLock { state in
            let left = state.own[key]?.filter { $0.value > asked } ?? [:]
            state.own[key] = left.isEmpty ? nil : left
        }
    }

    /// Ends `hold` when nobody will read its list again.
    func drop(_ hold: Int, of name: String, in context: ReaderContext) {
        let key = Key(context: context.key, part: .order(name))
        state.withLock { state in
            if state.holds[key]?.since == hold { state.holds[key] = nil }
        }
    }

    func removedPosts(since asked: Int, in context: ReaderContext) -> [String] {
        state.withLock { state in
            state.removed.compactMap { key, time in
                guard key.context == context.key, time > asked, case .post(let id) = key.part else { return nil }
                return id
            }
        }
    }

    /// The entries that joined the list `name` after `asked`, in the order they came.
    func arrivals(in name: String, since asked: Int, in context: ReaderContext) -> [String] {
        state.withLock { state in
            state.written.compactMap { key, time -> (String, Int)? in
                guard key.context == context.key, time > asked, case .entry(name, let id) = key.part else { return nil }
                return (id, time)
            }
            .sorted { $0.1 < $1.1 }.map(\.0)
        }
    }
}

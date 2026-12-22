import Foundation

/// Makes pictures a few at a time, those asked for last first: they are in view now. A picture that nobody waits for
/// any more is not made.
@MainActor final class PictureQueue<Key: Hashable & Sendable, Value: Sendable> {
    /// What one asker holds to say that it no longer waits.
    struct Ticket {
        fileprivate let key: Key
        fileprivate let number: Int
    }

    private let limit: Int
    private let make: @Sendable (Key) async -> Value?
    private var waiting: [Key] = []
    private var askers: [Key: [Int: (Value?) -> Void]] = [:]
    private var running: [Key: Task<Void, Never>] = [:]
    private var asked = 0
    /// Starts nothing while true.
    var paused = false {
        didSet { if oldValue, !paused { startNext() } }
    }

    init(limit: Int, make: @escaping @Sendable (Key) async -> Value?) {
        self.limit = limit
        self.make = make
    }

    func ask(for key: Key, then: @escaping (Value?) -> Void) -> Ticket {
        asked += 1
        askers[key, default: [:]][asked] = then
        if running[key]?.isCancelled != false {
            waiting.removeAll { $0 == key }
            waiting.append(key)
        }
        startNext()
        return Ticket(key: key, number: asked)
    }

    func leave(_ ticket: Ticket) {
        guard askers[ticket.key]?.removeValue(forKey: ticket.number) != nil, askers[ticket.key]?.isEmpty == true
        else { return }
        askers[ticket.key] = nil
        waiting.removeAll { $0 == ticket.key }
        running[ticket.key]?.cancel()
    }

    private func startNext() {
        // One that was cancelled and is wanted again waits for its first run to end.
        while !paused, running.count < limit, let place = waiting.lastIndex(where: { running[$0] == nil }) {
            let key = waiting.remove(at: place)
            running[key] = Task { [make] in
                let value = await make(key)
                running[key] = nil
                if !Task.isCancelled {
                    for tell in askers.removeValue(forKey: key)?.values.map({ $0 }) ?? [] { tell(value) }
                }
                startNext()
            }
        }
    }
}

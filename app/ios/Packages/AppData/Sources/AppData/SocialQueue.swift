import Domain
import Foundation

/// One writer per account, shared across all its windows. Persist each key before its first attempt.
actor SocialQueue: SocialOutbox {
    typealias Delivery = @Sendable (PendingSocialItem) async throws -> Void
    private let file: URL
    private let deliver: Delivery
    private let now: @Sendable () -> Date
    /// The request on its way for each post or account. None waits for that of another.
    private var sending = [String: Task<Void, Never>]()
    private var wake: Task<Void, Never>?
    private var observers = [UUID: AsyncStream<[PendingSocialItem]>.Continuation]()
    private var forgotten = false
    private let lifetime: TimeInterval = 24 * 3600

    init(file: URL, now: @escaping @Sendable () -> Date = { .now }, deliver: @escaping Delivery) {
        self.file = file
        self.now = now
        self.deliver = deliver
    }

    private func read() throws -> [PendingSocialItem] {
        guard !forgotten else { throw CancellationError() }
        guard FileManager.default.fileExists(atPath: file.path) else { return [] }
        return try JSONDecoder().decode([PendingSocialItem].self, from: Data(contentsOf: file))
    }

    private func save(_ rows: [PendingSocialItem]) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(rows).write(
            to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        for observer in observers.values { observer.yield(rows) }
    }

    func enqueue(_ action: PendingSocialAction) throws {
        var rows = try read().filter { $0.action.target != action.target }
        rows.append(PendingSocialItem(action: action, now: now()))
        try save(rows)
        resume()
    }

    func retry(_ id: UUID) throws {
        guard let row = try read().first(where: { $0.id == id && $0.failed }) else { return }
        try enqueue(row.action)
    }

    func discard(_ id: UUID) throws {
        try save(read().filter { $0.id != id })
    }

    func forget() {
        forgotten = true
        wake?.cancel()
        for task in sending.values { task.cancel() }
        try? FileManager.default.removeItem(at: file)
        for observer in observers.values {
            observer.yield([])
            observer.finish()
        }
        observers.removeAll()
    }

    nonisolated func observe() -> AsyncStream<[PendingSocialItem]> {
        AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            let id = UUID()
            let registration = Task { await self.register(id, continuation) }
            continuation.onTermination = { _ in
                Task {
                    await registration.value
                    await self.unregister(id)
                }
            }
        }
    }

    private func register(_ id: UUID, _ continuation: AsyncStream<[PendingSocialItem]>.Continuation) {
        guard let rows = try? read() else {
            continuation.finish()
            return
        }
        observers[id] = continuation
        continuation.yield(rows)
        resume()
    }

    private func unregister(_ id: UUID) {
        observers[id] = nil
    }

    func resume() {
        guard !forgotten else { return }
        wake?.cancel()
        do {
            let date = now()
            let waiting = try read().filter { !$0.failed && sending[$0.action.target] == nil }
            for row in waiting where due(row) <= date { start(row) }
            if let next = waiting.map(due).filter({ $0 > date }).min() {
                schedule(after: next.timeIntervalSince(date))
            }
        } catch {
            schedule(after: 30)
        }
    }

    private func start(_ row: PendingSocialItem) {
        sending[row.action.target] = Task {
            do {
                try await attempt(row)
                sending[row.action.target] = nil
                resume()
            } catch {
                // A storage failure leaves the last durable key intact.
                sending[row.action.target] = nil
                schedule(after: 30)
            }
        }
    }

    private func schedule(after seconds: TimeInterval) {
        wake?.cancel()
        wake = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(max(1, seconds))) } catch { return }
            await self?.resume()
        }
    }

    private func attempt(_ row: PendingSocialItem) async throws {
        var replacement: PendingSocialItem?
        if now().timeIntervalSince(row.created) >= lifetime {
            replacement = row
            replacement?.failed = true
        } else {
            do {
                try await deliver(row)
            } catch {
                replacement = row
                switch error {
                case TimelineLoadError.rateLimited(let seconds):
                    replacement?.retryAt = now().addingTimeInterval(TimeInterval(max(seconds ?? 30, 1)))
                case TimelineLoadError.unreachable, is URLError:
                    replacement?.retryAt = now().addingTimeInterval(30)
                case TimelineLoadError.problem(let title, let status):
                    if status >= 500 || status == 408 {
                        replacement?.retryAt = now().addingTimeInterval(30)
                    } else {
                        replacement?.failed = true
                        replacement?.reason = title
                    }
                default:
                    replacement?.failed = true
                }
            }
        }
        // A newer tap can replace this request while its response is in flight.
        guard !forgotten else { return }
        var rows = try read()
        if let index = rows.firstIndex(where: { $0.id == row.id }) {
            if let replacement { rows[index] = replacement } else { rows.remove(at: index) }
            try save(rows)
        }
    }

    private func due(_ item: PendingSocialItem) -> Date {
        min(item.retryAt, item.created.addingTimeInterval(lifetime))
    }
}

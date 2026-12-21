import Foundation

nonisolated struct ImagePlayback: Sendable {
    let ends: [TimeInterval]

    init(delays: [TimeInterval]) {
        var total: TimeInterval = 0
        ends = delays.map { delay in
            total += delay.isFinite && delay >= 0.02 ? delay : 0.1
            return total
        }
    }

    func index(at time: TimeInterval) -> Int {
        guard ends.count > 1, let duration = ends.last else { return 0 }
        let offset = time.truncatingRemainder(dividingBy: duration)
        return ends.firstIndex(where: { offset < $0 }) ?? 0
    }

    static func plays(systemReduced: Bool, appReduced: Bool, held: Bool) -> Bool {
        held || !(systemReduced || appReduced)
    }
}

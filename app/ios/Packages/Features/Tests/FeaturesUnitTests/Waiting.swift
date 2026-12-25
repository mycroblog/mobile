/// Waits until `condition` holds, or gives up after a while.
@MainActor func eventually(_ condition: () -> Bool) async -> Bool {
    for _ in 0..<10_000 {
        if condition() { return true }
        await Task.yield()
    }
    return condition()
}

/// Holds whoever waits until it is opened.
@MainActor final class Gate {
    private(set) var isOpen = false
    private(set) var waiting = 0

    func open() { isOpen = true }

    func pass() async {
        waiting += 1
        while !isOpen { await Task.yield() }
    }
}

// The gestures on one element or point besides a tap: a swipe across it, as on a list row, and a long press.
import XCTest

extension Driver {
    /// How far a swipe stays from the left and right edges of the screen, in points: nearer, it is the system's
    /// (going back, an edge gesture).
    private static let edgeMargin = 40.0
    /// The part of the element's width that a swipe across it travels.
    private static let travel = 0.6
    /// How far a swipe from a point travels, in points.
    private static let reach = 240.0
    /// The shortest travel that is still a swipe, in points.
    private static let shortest = 32.0
    /// How fast the finger of a swipe moves, in points a second.
    private static let speed: XCUIGestureVelocity = 600
    /// How long a long press holds, in seconds.
    private static let hold: TimeInterval = 1

    /// Drags a finger across the element of `label` or `id`, centered on what is visible of it and on its vertical
    /// middle, or from the point `x`, `y`. `left` moves the finger from right to left. The frame of a queried element
    /// is in screen points, also in an iPadOS window.
    func swipe(_ request: [String: Any], in app: XCUIApplication, _ appID: String?) throws {
        guard let direction = request["direction"] as? String, ["left", "right"].contains(direction) else {
            throw Failure("swipe needs a direction: left or right")
        }
        let sign = direction == "left" ? -1.0 : 1.0
        let cramped = Failure("swipe: there is too little room to swipe \(direction) there")
        let display = CGRect(origin: .zero, size: XCUIScreen.main.screenshot().image.size)
        let lane = display.insetBy(dx: Self.edgeMargin, dy: 0)
        let from: Double
        let to: Double
        let y: Double
        if let x = number(request["x"]), let pointY = number(request["y"]) {
            guard lane.contains(CGPoint(x: x, y: pointY)) else {
                throw Failure(
                    "swipe: the point is off the screen or within \(Int(Self.edgeMargin)) points of its left or right "
                        + "edge, where a swipe is the system's")
            }
            from = x
            to = min(max(x + sign * Self.reach, lane.minX), lane.maxX)
            y = pointY
        } else {
            let frame = try element(request, in: app).frame
            let visible = frame.intersection(display)
            guard !visible.isEmpty else { throw Failure("swipe: the element is off the screen: scroll to it first") }
            let room = visible.intersection(lane)
            guard !room.isEmpty else { throw cramped }
            let distance = min(frame.width * Self.travel, room.width)
            from = room.midX - sign * distance / 2
            to = room.midX + sign * distance / 2
            y = visible.midY
        }
        guard abs(to - from) >= Self.shortest else { throw cramped }
        let start = screen.point(x: from, y: y, appID)
        let end = screen.point(x: to, y: y, appID)
        start.press(forDuration: 0.05, thenDragTo: end, withVelocity: Self.speed, thenHoldForDuration: 0)
    }

    /// Holds a finger on the element of `label` or `id`, or on the point `x`, `y`.
    func press(_ request: [String: Any], in app: XCUIApplication, _ appID: String?) throws {
        if let x = number(request["x"]), let y = number(request["y"]) {
            screen.point(x: x, y: y, appID).press(forDuration: Self.hold)
        } else {
            try element(request, in: app).press(forDuration: Self.hold)
        }
    }
}

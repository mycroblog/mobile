import XCTest

/// The scenes of the store screenshots, each from a launch of its own, for tools/shots, which starts a my with their
/// content, signs in to it, and names here what to open (SHOTS_*). Any other run of the UI tests skips them.
@MainActor
final class ScreenshotTests: XCTestCase {
    /// One picture: its name, the title of the destination it is in, the row that is opened there, if any, and what must
    /// show before the picture is taken.
    struct Scene: Decodable {
        let name: String
        let destination: String
        let row: Shown?
        let shows: Shown
    }

    /// An element found by the ID that ends its identifier, or by a part of its label.
    struct Shown: Decodable {
        let id: String?
        let label: String?

        var predicate: NSPredicate {
            if let id { return NSPredicate(format: "identifier ENDSWITH %@", id) }
            return NSPredicate(format: "label CONTAINS %@", label ?? "")
        }
    }

    func testScenes() throws {
        let environment = ProcessInfo.processInfo.environment
        guard let folder = environment["SHOTS_DIR"] else { throw XCTSkip("Only tools/shots takes the screenshots") }
        let scenes = try JSONDecoder().decode([Scene].self, from: Data(XCTUnwrap(environment["SHOTS_SCENES"]).utf8))
        let account = try XCTUnwrap(environment["SHOTS_ACCOUNT"])
        let language = try XCTUnwrap(environment["SHOTS_LANGUAGE"])
        let locale = try XCTUnwrap(environment["SHOTS_LOCALE"])
        let more = try XCTUnwrap(environment["SHOTS_MORE"])
        XCUIDevice.shared.orientation = .portrait

        // A scene that fails leaves the others to be taken, and the driver names the missing ones.
        continueAfterFailure = true
        for scene in scenes {
            let began = Date.now
            let app = XCUIApplication()
            app.launchArguments = [
                "-AppleLanguages", "(\(language))", "-AppleLocale", locale, "-accountsForTesting", account,
            ]
            app.launch()
            var opened = openDestination(scene.destination, more: more, in: app)
            if opened, let row = scene.row { opened = open(row, in: app) }
            let shown = app.descendants(matching: .any).matching(scene.shows.predicate).firstMatch
            if opened, comes(shown, below: scene.row != nil, in: app) {
                let file = URL(filePath: folder).appending(component: "\(scene.name).png")
                let (picture, settled) = Self.settledScreen()
                try picture.write(to: file)
                // The driver shows it, so that a slow scene is seen.
                print("shot \(scene.name) \(Int(Date.now.timeIntervalSince(began))) s\(settled ? "" : " unsettled")")
            } else {
                XCTFail("\(scene.name) in \(language) does not show \(scene.shows):\n\(app.debugDescription)")
            }
            // The next launch restores what is open: leave it as a reader does.
            if scene.row != nil { goBack(in: app) }
            app.terminate()
        }
    }

    /// The destination in the tab bar or the sidebar, or a row of More: whichever can be tapped.
    private func place(_ title: String, in app: XCUIApplication) -> XCUIElement? {
        [app.tabBars.buttons[title], app.buttons[title], app.cells[title]].map(\.firstMatch)
            .first { $0.exists && $0.isHittable }
    }

    private func waitForPlace(_ title: String, seconds: Int, in app: XCUIApplication) -> XCUIElement? {
        for _ in 0..<seconds {
            if let found = place(title, in: app) { return found }
            Thread.sleep(forTimeInterval: 1)
        }
        return place(title, in: app)
    }

    private func openDestination(_ title: String, more: String, in app: XCUIApplication) -> Bool {
        // The bar shows once the account is signed in.
        for _ in 0..<45 where place(title, in: app) == nil && place(more, in: app) == nil {
            Thread.sleep(forTimeInterval: 1)
        }
        if place(title, in: app) == nil, let more = place(more, in: app) {
            more.tap()
            // More shows what was opened from it before, over its list.
            if waitForPlace(title, seconds: 3, in: app) == nil { goBack(in: app) }
        }
        guard let destination = waitForPlace(title, seconds: 10, in: app) else { return false }
        destination.tap()
        return true
    }

    /// Waits for the element. In a screen that was opened it may be below the edge of a small screen, where a lazy list
    /// has not made it yet: then the screen moves up by small steps until it shows.
    private func comes(_ element: XCUIElement, below: Bool, in app: XCUIApplication) -> Bool {
        guard below else { return element.waitForExistence(timeout: 45) }
        if element.waitForExistence(timeout: 10), element.isHittable { return true }
        for _ in 0..<10 {
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.48))
            from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
            if element.waitForExistence(timeout: 2), element.isHittable { return true }
        }
        return element.exists
    }

    private func goBack(in app: XCUIApplication) {
        let back = app.navigationBars.buttons["BackButton"].firstMatch
        if back.waitForExistence(timeout: 5), back.isHittable { back.tap() }
    }

    /// Scrolls to the row and taps near its top, where a post has its author and no picture to open instead.
    private func open(_ row: Shown, in app: XCUIApplication) -> Bool {
        let kinds: XCUIElementQuery =
            row.id == nil ? app.buttons : app.descendants(matching: .any)
        let predicate =
            row.id.map { NSPredicate(format: "identifier == %@", "timeline-entry-\($0)") } ?? row.predicate
        let element = kinds.matching(predicate).firstMatch
        _ = element.waitForExistence(timeout: row.id == nil ? 45 : 15)
        for _ in 0..<12 where !isClear(element, in: app) {
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4))
            from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        guard isClear(element, in: app) else { return false }
        element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
        return true
    }

    /// Whether the top of the row is on the screen, clear of the bars.
    private func isClear(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        guard element.exists, element.isHittable else { return false }
        let top = element.frame.minY
        return top > app.frame.height * 0.08 && top < app.frame.height * 0.75
    }

    /// The whole screen with its status bar, once two pictures a second apart are the same: the pictures of the posts
    /// have loaded, and nothing moves.
    static func settledScreen() -> (picture: Data, settled: Bool) {
        var last = Data()
        for _ in 0..<15 {
            let next = XCUIScreen.main.screenshot().pngRepresentation
            if next == last { return (next, true) }
            last = next
            Thread.sleep(forTimeInterval: 1)
        }
        return (last, false)
    }
}

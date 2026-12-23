import XCTest

/// The scenes of the store screenshots, for `task ios:shots`: scenes.json in the folder SHOTS_DIR, which
/// tools/shots/ios.mjs writes, names what to open and what shows then, and the pictures go next to it.
/// The app plays the recording of the scene (RecordedMy) and opens on its screen, so nothing here taps. Any other run
/// of the UI tests skips them.
@MainActor
final class ScreenshotTests: XCTestCase {
    struct Scene: Decodable {
        /// The name of the picture, without its extension.
        let name: String
        let arguments: [String]
        /// The identifier, or a part of the label, of what is on the screen once the scene has loaded.
        let shows: String
    }

    func testScenes() throws {
        let environment = ProcessInfo.processInfo.environment
        guard let path = environment["SHOTS_DIR"] else { throw XCTSkip("Only task ios:shots takes the screenshots") }
        let folder = URL(filePath: path)
        let list = try Data(contentsOf: folder.appending(component: "scenes.json"))
        let languages = try JSONDecoder().decode([[Scene]].self, from: list)
        XCUIDevice.shared.orientation = .portrait
        for scenes in languages {
            var failed = false
            for scene in scenes where try !take(scene, into: folder) { failed = true }
            // What fails in one language fails in every one.
            if failed { return }
        }
    }

    /// Opens the scene and writes its picture. Returns false, with the test failed, when it does not show what it must.
    private func take(_ scene: Scene, into folder: URL) throws -> Bool {
        let app = XCUIApplication()
        app.launchArguments = scene.arguments
        app.launch()
        defer { app.terminate() }
        let content = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == %@ OR label CONTAINS %@", scene.shows, scene.shows))
            .firstMatch
        let shown = content.waitForExistence(timeout: 30)
        let (picture, settled) = Self.settledScreen()
        let name = shown && settled ? scene.name : "failed-\(scene.name)"
        try picture.write(to: folder.appending(component: "\(name).png"))
        if !shown { XCTFail("\(scene.name) does not show \(scene.shows):\n\(app.debugDescription)") }
        if !settled { XCTFail("\(scene.name) keeps moving") }
        return shown && settled
    }

    /// The whole screen with its status bar, once two pictures a second apart are the same: the pictures of the posts
    /// have loaded, and nothing moves.
    private static func settledScreen() -> (picture: Data, settled: Bool) {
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

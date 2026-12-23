import UIKit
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
        /// The identifier of what is on the screen once the scene has loaded.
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
            for scene in scenes {
                // Once more, because a simulator that has just booted can be too slow for its first launches.
                var problem = try take(scene, into: folder)
                if problem != nil { problem = try take(scene, into: folder) }
                guard let problem else { continue }
                XCTFail(problem)
                failed = true
            }
            // What fails in one language fails in every one.
            if failed { return }
        }
    }

    /// Opens the scene and writes its picture. Returns what is wrong when it does not show what it must.
    private func take(_ scene: Scene, into folder: URL) throws -> String? {
        let app = XCUIApplication()
        app.launchArguments = scene.arguments
        app.launchEnvironment["TZ"] = "UTC"  // in which the event is on Saturday evening, as its texts say
        app.launch()
        defer { app.terminate() }
        let content = app.descendants(matching: .any).matching(identifier: scene.shows).firstMatch
        let shown = content.waitForExistence(timeout: 90)
        let (picture, settled) = Self.settledScreen()
        let name = shown && settled ? scene.name : "failed-\(scene.name)"
        try picture.write(to: folder.appending(component: "\(name).png"))
        if !shown { return "\(scene.name) does not show \(scene.shows):\n\(app.debugDescription)" }
        return settled ? nil : "\(scene.name) keeps moving"
    }

    /// The whole screen with its status bar, once three pictures a second apart are the same: the pictures of the posts
    /// have loaded, and nothing moves.
    private static func settledScreen() -> (picture: Data, settled: Bool) {
        var picture = Data()
        var last: Data?
        var repeats = 0
        for _ in 0..<20 {
            let screen = XCUIScreen.main.screenshot()
            let next = pixels(of: screen.image)
            picture = screen.pngRepresentation
            repeats = next != nil && next == last ? repeats + 1 : 0
            if repeats == 2 { return (picture, true) }
            last = next
            Thread.sleep(forTimeInterval: 1)
        }
        return (picture, false)
    }

    /// The pixels themselves: nothing says that two PNG files of the same screen have the same bytes.
    private static func pixels(of image: UIImage) -> Data? {
        guard let image = image.cgImage,
            let context = CGContext(
                data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4,
                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        return context.data.map { Data(bytes: $0, count: context.bytesPerRow * context.height) }
    }
}

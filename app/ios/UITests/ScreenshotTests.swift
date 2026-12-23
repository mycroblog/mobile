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
        /// The pixels of the display that is photographed, held one way or the other.
        let width: Int
        let height: Int
        /// The angle in radians to which the iPhone Duo is opened. The other devices have none.
        let hinge: Double?
    }

    private struct Problem: Error, CustomStringConvertible { let description: String }

    /// Until then a display may still be black: that of the iPhone Duo is for some minutes after the simulator booted.
    private let lit = Date.now + 300

    func testScenes() throws {
        let environment = ProcessInfo.processInfo.environment
        guard let path = environment["SHOTS_DIR"] else { throw XCTSkip("Only task ios:shots takes the screenshots") }
        let folder = URL(filePath: path)
        let list = try Data(contentsOf: folder.appending(component: "scenes.json"))
        let languages = try JSONDecoder().decode([[Scene]].self, from: list)
        if let angle = languages.first?.first?.hinge {
            try fold(to: angle)
        } else {
            XCUIDevice.shared.orientation = .portrait
        }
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

    /// By name, because only the XCTest of Xcode 27.3 and later has `XCUIDevice.hinge`, and the other devices do without.
    private func fold(to angle: Double) throws {
        let device = XCUIDevice.shared
        guard device.responds(to: NSSelectorFromString("hinge")) else {
            throw Problem(
                description: "The iPhone Duo can be opened and closed by a test only with Xcode 27.3 or later")
        }
        guard let hinge = device.value(forKey: "hinge") as? NSObject else {
            throw Problem(description: "The simulator has no hinge")
        }
        hinge.setValue(angle, forKey: "angle")
        Thread.sleep(forTimeInterval: 3)
    }

    /// Opens the scene and writes its picture. Returns what is wrong when it does not show what it must.
    private func take(_ scene: Scene, into folder: URL) throws -> String? {
        let app = XCUIApplication()
        app.launchArguments = scene.arguments
        app.launchEnvironment["TZ"] = "UTC"  // in which the event is on Saturday evening, as its texts say
        app.launch()
        defer { app.terminate() }
        let elements = app.descendants(matching: .any)
        // The app says when the scene has all it asked for (RecordedMy).
        let missing = [scene.shows, "store-scene-loaded"].first {
            !elements.matching(identifier: $0).firstMatch.waitForExistence(timeout: 90)
        }
        let shot = missing == nil ? display(of: scene) : nil
        let problem: String?
        if let missing {
            problem = "does not show \(missing):\n\(app.debugDescription)"
        } else if let size = shot?.image.size {
            let lies = (size.width > size.height) != (app.frame.width > app.frame.height)
            problem = lies ? "lies on its side: the app has \(app.frame)" : nil
        } else {
            problem = "needs a display of \(scene.width)x\(scene.height) pixels that is not blank"
        }
        let name = problem == nil ? scene.name : "failed-\(scene.name)"
        let picture = shot ?? XCUIScreen.main.screenshot()
        try picture.pngRepresentation.write(to: folder.appending(component: "\(name).png"))
        return problem.map { "\(scene.name) \($0)" }
    }

    /// The whole display of the scene's size with its status bar, once it is lit.
    private func display(of scene: Scene) -> XCUIScreenshot? {
        while true {
            let displays = XCUIScreen.screens.map { $0.screenshot() }.filter { shot in
                guard let image = shot.image.cgImage else { return false }
                return [image.width, image.height].sorted() == [scene.width, scene.height].sorted()
            }
            let drawn = displays.first { Self.pixels(of: $0.image).map(Self.isBlank) == false }
            if let drawn { return drawn }
            // It is worth waiting for a display that is still black, but not for one that is not there.
            if displays.isEmpty || .now >= lit { return nil }
            Thread.sleep(forTimeInterval: 1)
        }
    }

    private static func isBlank(_ pixels: Data) -> Bool {
        pixels.withUnsafeBytes { bytes in
            let colors = bytes.bindMemory(to: UInt32.self)
            return colors.allSatisfy { $0 == colors.first }
        }
    }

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

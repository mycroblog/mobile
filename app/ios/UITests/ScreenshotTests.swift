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
        // The main one is the display of the iPhone Duo that is on.
        var shot = XCUIScreen.main.screenshot()
        while missing == nil, Self.isBlank(shot.image), .now < lit {
            Thread.sleep(forTimeInterval: 1)
            shot = XCUIScreen.main.screenshot()
        }
        let picture = Self.upright(shot, of: scene)
        // The frame of the app itself stays upright on the inner display of the iPhone Duo.
        let window = app.windows.firstMatch.frame
        var problem: String?
        if let missing {
            problem = "does not show \(missing):\n\(app.debugDescription)"
        } else if Self.isBlank(shot.image) {
            problem = "is blank"
        } else if picture == nil {
            let size = shot.image.cgImage.map { "\($0.width)x\($0.height)" } ?? "no"
            problem = "has \(size) pixels, not \(scene.width)x\(scene.height)"
        } else if (shot.image.size.width > shot.image.size.height) != (window.width > window.height) {
            problem = "lies on its side: the window has \(window)"
        }
        let name = problem == nil ? scene.name : "failed-\(scene.name)"
        try (picture ?? shot.pngRepresentation).write(to: folder.appending(component: "\(name).png"))
        return problem.map { "\(scene.name) \($0)" }
    }

    /// The picture with the pixels of the display, or nil when it is of another one. XCTest returns that of the inner
    /// display of the iPhone Duo turned, and without the last row and column, which here repeat what is next to them.
    private static func upright(_ shot: XCUIScreenshot, of scene: Scene) -> Data? {
        guard let pixels = shot.image.cgImage else { return nil }
        let lengths = [scene.width, scene.height].sorted()
        let missing = zip(lengths, [pixels.width, pixels.height].sorted()).map(-)
        guard missing.allSatisfy({ 0...1 ~= $0 }) else { return nil }
        if missing == [0, 0], shot.image.imageOrientation == .up { return shot.pngRepresentation }
        let isWide = shot.image.size.width > shot.image.size.height
        let size = CGSize(width: lengths[isWide ? 1 : 0], height: lengths[isWide ? 0 : 1])
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).pngData { _ in
            shot.image.draw(in: CGRect(origin: .zero, size: size))
            let scale = shot.image.scale
            let drawn = CGSize(width: shot.image.size.width * scale, height: shot.image.size.height * scale)
            shot.image.draw(in: CGRect(origin: .zero, size: drawn))
        }
    }

    private static func isBlank(_ image: UIImage) -> Bool {
        guard let pixels = pixels(of: image) else { return true }
        return pixels.withUnsafeBytes { bytes in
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

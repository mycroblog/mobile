import Foundation
import ImageIO
import UIKit

/// What the grid shows of an emoji: the glyph of Unicode, or the still picture of the server's.
nonisolated enum EmojiPicture: Hashable, Sendable {
    case glyph(String)
    case still(URL)
}

/// The font that draws emoji, the same on every device and in the web client. The system's emoji stay where it is
/// missing.
nonisolated enum EmojiFont {
    /// Its PostScript name. `UIAppFonts` of the app registers it.
    static let name = "NotoColorEmoji"

    static func font(size: CGFloat) -> UIFont { UIFont(name: name, size: size) ?? .systemFont(ofSize: size) }

    /// `glyph` in a square of `side` points.
    static func picture(of glyph: String, side: CGFloat, scale: CGFloat) -> UIImage {
        // The font sets a glyph 1.25 times as wide as its size.
        let text = NSAttributedString(string: glyph, attributes: [.font: font(size: side * 0.8)])
        let format = UIGraphicsImageRendererFormat()
        format.scale = scale
        format.opaque = false
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let size = text.size()
            text.draw(at: CGPoint(x: (side - size.width) / 2, y: (side - size.height) / 2))
        }
    }
}

/// The pictures of the grids at the size of their cells, made off the main thread and kept up to a limit of memory.
final class EmojiPictures {
    nonisolated struct Key: Hashable, Sendable {
        let picture: EmojiPicture
        /// The side of the square that it fits in, in points.
        let side: CGFloat
        let scale: CGFloat

        var name: NSString {
            switch picture {
            case .glyph(let glyph): "\(side) \(scale) \(glyph)" as NSString
            case .still(let url): "\(side) \(scale) \(url.absoluteString)" as NSString
            }
        }
    }

    static let shared = EmojiPictures()

    private let cache = NSCache<NSString, UIImage>()
    private let glyphs: PictureQueue<Key, UIImage>
    private let stills: PictureQueue<Key, UIImage>

    private init() {
        // About a thousand cells of a phone.
        cache.totalCostLimit = 40 * 1024 * 1024
        glyphs = PictureQueue(limit: 3, make: Self.draw)
        stills = PictureQueue(limit: 6, make: Self.load)
    }

    /// Whether the grid passes too fast to ask the server for pictures.
    var hasty: Bool {
        get { stills.paused }
        set { stills.paused = newValue }
    }

    func kept(_ key: Key) -> UIImage? { cache.object(forKey: key.name) }

    /// Makes the picture and tells it once. Call what it returns when it is not needed any more.
    func ask(for key: Key, then: @escaping (UIImage) -> Void) -> () -> Void {
        let queue = if case .glyph = key.picture { glyphs } else { stills }
        let ticket = queue.ask(for: key) { [cache] image in
            guard let image else { return }
            let pixels = image.size.width * image.scale * image.size.height * image.scale
            cache.setObject(image, forKey: key.name, cost: Int(pixels) * 4)
            then(image)
        }
        return { queue.leave(ticket) }
    }

    /// The picture of a glyph at once, for the few of a menu.
    func glyph(_ glyph: String, side: CGFloat, scale: CGFloat) -> UIImage {
        let key = Key(picture: .glyph(glyph), side: side, scale: scale)
        if let kept = kept(key) { return kept }
        let image = EmojiFont.picture(of: glyph, side: side, scale: scale)
        cache.setObject(image, forKey: key.name, cost: Int(side * scale * side * scale) * 4)
        return image
    }

    @concurrent private static func draw(_ key: Key) async -> UIImage? {
        guard !Task.isCancelled, case .glyph(let glyph) = key.picture else { return nil }
        return EmojiFont.picture(of: glyph, side: key.side, scale: key.scale)
    }

    /// The first frame of the server's picture, decoded no larger than the cell shows it.
    @concurrent private static func load(_ key: Key) async -> UIImage? {
        guard case .still(let url) = key.picture,
            let (data, _) = try? await URLSession.shared.data(from: url), !Task.isCancelled,
            let source = CGImageSourceCreateWithData(data as CFData, nil)
        else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: Int(key.side * key.scale),
            kCGImageSourceShouldCacheImmediately: true,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
            .map { UIImage(cgImage: $0, scale: key.scale, orientation: .up) }
    }
}

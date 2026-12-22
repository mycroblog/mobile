import AVFoundation
import Foundation
import ImageIO

/// Decode a small, oriented preview while the original file is still available to the importer.
enum ComposerThumbnail {
    @concurrent nonisolated static func make(_ url: URL, mimeType: String) async -> CGImage? {
        guard !Task.isCancelled else { return nil }
        if mimeType.hasPrefix("video/") {
            let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
            generator.appliesPreferredTrackTransform = true
            generator.maximumSize = CGSize(width: 240, height: 240)
            return try? await generator.image(at: .zero).image
        }
        guard mimeType.hasPrefix("image/"),
            let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary)
        else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: 240,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }
}

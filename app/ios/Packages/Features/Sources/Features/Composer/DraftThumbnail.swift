import AVFoundation
import Domain
import ImageIO
import SwiftUI
import UIKit

/// The picture of an attachment of a draft: from the file kept on this device, or from the server's preview.
struct DraftThumbnail: View {
    enum Source: Hashable {
        case staged(DraftMedia)
        case server(SavedMedia)

        /// The first attachment of `draft`, in the order the post shows them.
        init?(first draft: PostDraft) {
            if let saved = draft.savedMedia?.first {
                self = .server(saved)
            } else if let media = draft.media.first {
                self = .staged(media)
            } else {
                return nil
            }
        }

        var id: String {
            switch self {
            case .staged(let media): media.id
            case .server(let media): media.id
            }
        }

        fileprivate var symbol: String {
            guard case .staged(let media) = self else { return "photo" }
            if media.mimeType.hasPrefix("video/") { return "video" }
            return media.mimeType.hasPrefix("audio/") ? "waveform" : "photo"
        }

        fileprivate var isVideo: Bool {
            if case .staged(let media) = self { media.mimeType.hasPrefix("video/") } else { false }
        }
    }

    let source: Source
    let outbox: any PostOutbox
    let client: (any DraftService)?
    @State private var image: UIImage?

    var body: some View {
        Color.secondary.opacity(0.1)
            .overlay {
                if let image {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: source.symbol).font(.title2)
                }
            }
            .overlay {
                if image != nil, source.isVideo {
                    Image(systemName: "play.circle.fill")
                        .font(.title2)
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, .black.opacity(0.5))
                }
            }
            .clipped()
            .accessibilityHidden(true)
            .task(id: source.id) {
                image = await DraftThumbnails.shared.image(of: source, outbox: outbox, client: client)
            }
    }
}

/// The thumbnails of the drafts on screen. They are made again from the stored files when memory let them go.
final class DraftThumbnails {
    static let shared = DraftThumbnails()
    private let cache = NSCache<NSString, UIImage>()

    private init() { cache.countLimit = 24 }

    func image(
        of source: DraftThumbnail.Source, outbox: any PostOutbox, client: (any DraftService)?
    ) async -> UIImage? {
        if let known = cache.object(forKey: source.id as NSString) { return known }
        let image: UIImage?
        switch source {
        case .staged(let media): image = await staged(media, outbox: outbox)
        case .server(let media): image = await preview(media, client: client)
        }
        if let image { store(image, for: source.id) }
        return image
    }

    func store(_ image: UIImage, for id: String) { cache.setObject(image, forKey: id as NSString) }

    /// The attachment `id` is now known as `other`, after an upload.
    func rename(_ id: String, to other: String) {
        if let image = cache.object(forKey: id as NSString) { store(image, for: other) }
    }

    private func staged(_ media: DraftMedia, outbox: any PostOutbox) async -> UIImage? {
        guard !media.mimeType.hasPrefix("audio/"), let file = try? await outbox.copy(of: media) else { return nil }
        defer { try? FileManager.default.removeItem(at: file) }
        return await Self.make(file, mimeType: media.mimeType)
    }

    private func preview(_ media: SavedMedia, client: (any DraftService)?) async -> UIImage? {
        var url = media.preview
        if url == nil, let client { url = try? await client.mediaPreview(media.id) }
        guard let url else { return nil }
        return await ImageFrameCache.shared.load(url, pixels: 900)?.frame(0)
    }

    /// Decodes a small, oriented picture of the file.
    static func make(_ url: URL, mimeType: String) async -> UIImage? {
        await decode(url, mimeType: mimeType).map { UIImage(cgImage: $0) }
    }

    @concurrent nonisolated private static func decode(_ url: URL, mimeType: String) async -> CGImage? {
        guard !Task.isCancelled else { return nil }
        if mimeType.hasPrefix("video/") {
            let generator = AVAssetImageGenerator(asset: AVURLAsset(url: url))
            generator.appliesPreferredTrackTransform = true
            generator.maximumSize = CGSize(width: 900, height: 900)
            return try? await generator.image(at: .zero).image
        }
        guard mimeType.hasPrefix("image/"),
            let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary)
        else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: 900,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }
}

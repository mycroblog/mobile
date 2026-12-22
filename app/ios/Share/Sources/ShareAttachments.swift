import API
import Domain
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Read one representation per provider. A Photos or Files item may also advertise a file URL.
extension NSItemProvider {
    @MainActor var mediaType: UTType? {
        registeredTypeIdentifiers.compactMap { UTType($0) }.first {
            $0.conforms(to: .image) || $0.conforms(to: .movie) || $0.conforms(to: .audio)
        }
    }

    @MainActor func sharedLink() async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            _ = loadObject(ofClass: NSURL.self) { @Sendable object, _ in
                guard let link = object as? URL else {
                    continuation.resume(throwing: ShareInput.Failure.unsupported)
                    return
                }
                continuation.resume(returning: link)
            }
        }
    }

    @MainActor func sharedText() async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            _ = loadObject(ofClass: NSString.self) { @Sendable object, _ in
                guard let text = object as? String else {
                    continuation.resume(throwing: ShareInput.Failure.unsupported)
                    return
                }
                continuation.resume(returning: text)
            }
        }
    }

    @MainActor func copyMedia(_ type: UTType, staged: Int, using delivery: ShareDelivery) async throws -> SharedMedia {
        try await withCheckedThrowingContinuation { continuation in
            _ = loadFileRepresentation(forTypeIdentifier: type.identifier) { @Sendable file, _ in
                // The system deletes the file as soon as this callback returns. Only the durable ID crosses it.
                continuation.resume(
                    with: Result { try ShareFile.copy(file, type: type, staged: staged, using: delivery) })
            }
        }
    }
}

/// The app's own copy of one attachment.
nonisolated struct SharedMedia: Sendable {
    let media: DraftMedia
    /// The bytes staged for the whole share, this one included.
    let total: Int
    /// A small JPEG of an image.
    var thumbnail: Data?
}

private nonisolated enum ShareFile {
    static func copy(_ url: URL?, type: UTType, staged: Int, using delivery: ShareDelivery) throws -> SharedMedia {
        guard let url, url.isFileURL else { throw ShareInput.Failure.unsupported }
        let properties = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard properties.isRegularFile == true, properties.isSymbolicLink != true, let size = properties.fileSize
        else { throw ShareInput.Failure.unsupported }

        let total = try ShareInput.totalBytes(staged: staged, adding: size)
        if type.conforms(to: .image) {
            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
                let identifier = CGImageSourceGetType(source),
                let imageType = UTType(identifier as String)
            else { throw ShareInput.Failure.unsupported }
            if imageType.conforms(to: .heic) || imageType.conforms(to: .heif) {
                return try copyJPEG(source, staged: staged, using: delivery)
            }
            let mimeType = try ShareInput.mimeType(forFileExtension: imageType.preferredFilenameExtension ?? "")
            return SharedMedia(
                media: try delivery.stage(url, mimeType: mimeType), total: total,
                thumbnail: imageType.conforms(to: .jpeg) || isSmall(source) ? thumbnail(of: source) : nil)
        }
        let suffix = url.pathExtension.isEmpty ? (type.preferredFilenameExtension ?? "") : url.pathExtension
        let mimeType = try ShareInput.mimeType(forFileExtension: suffix)
        guard mimeType.hasPrefix("video/") || mimeType.hasPrefix("audio/") else {
            throw ShareInput.Failure.unsupported
        }
        return SharedMedia(media: try delivery.stage(url, mimeType: mimeType), total: total)
    }

    /// Camera images can be HEIF. Decode a bounded, oriented version for the server's JPEG upload.
    private static func copyJPEG(
        _ source: CGImageSource, staged: Int, using delivery: ShareDelivery
    ) throws -> SharedMedia {
        let output = try jpeg(of: source, within: 2048)
        defer { try? FileManager.default.removeItem(at: output) }
        let size = try output.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        let total = try ShareInput.totalBytes(staged: staged, adding: size)
        return SharedMedia(
            media: try delivery.stage(output, mimeType: "image/jpeg"), total: total, thumbnail: thumbnail(of: source))
    }

    /// Whether `source` can be decoded whole, as a PNG is for its thumbnail, in the little memory an extension has.
    private static func isSmall(_ source: CGImageSource) -> Bool {
        let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
        guard let width = properties?[kCGImagePropertyPixelWidth] as? Int,
            let height = properties?[kCGImagePropertyPixelHeight] as? Int
        else { return false }
        return width * height <= 16_000_000
    }

    private static func thumbnail(of source: CGImageSource) -> Data? {
        guard let file = try? jpeg(of: source, within: 240) else { return nil }
        defer { try? FileManager.default.removeItem(at: file) }
        return try? Data(contentsOf: file)
    }

    /// A temporary file, which the caller removes.
    private static func jpeg(of source: CGImageSource, within pixels: Int) throws -> URL {
        let output = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString + ".jpg")
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels,
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
            let destination = CGImageDestinationCreateWithURL(
                output as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw ShareInput.Failure.unsupported }
        CGImageDestinationAddImage(destination, image, nil)
        guard CGImageDestinationFinalize(destination) else {
            try? FileManager.default.removeItem(at: output)
            throw ShareInput.Failure.unsupported
        }
        return output
    }
}

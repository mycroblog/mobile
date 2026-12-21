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

    @MainActor func copyMedia(_ type: UTType, staged: Int, using delivery: ShareDelivery) async throws -> (
        DraftMedia, Int
    ) {
        try await withCheckedThrowingContinuation { continuation in
            _ = loadFileRepresentation(forTypeIdentifier: type.identifier) { @Sendable file, _ in
                // The system deletes the file as soon as this callback returns. Only the durable ID crosses it.
                continuation.resume(
                    with: Result { try ShareFile.copy(file, type: type, staged: staged, using: delivery) })
            }
        }
    }
}

private nonisolated enum ShareFile {
    static func copy(_ url: URL?, type: UTType, staged: Int, using delivery: ShareDelivery) throws -> (DraftMedia, Int)
    {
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
            return (try delivery.stage(url, mimeType: mimeType), total)
        }
        let suffix = url.pathExtension.isEmpty ? (type.preferredFilenameExtension ?? "") : url.pathExtension
        let mimeType = try ShareInput.mimeType(forFileExtension: suffix)
        guard mimeType.hasPrefix("video/") || mimeType.hasPrefix("audio/") else {
            throw ShareInput.Failure.unsupported
        }
        return (try delivery.stage(url, mimeType: mimeType), total)
    }

    /// Camera images can be HEIF. Decode a bounded, oriented version for the server's JPEG upload.
    private static func copyJPEG(_ source: CGImageSource, staged: Int, using delivery: ShareDelivery) throws -> (
        DraftMedia, Int
    ) {
        let output = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString + ".jpg")
        defer { try? FileManager.default.removeItem(at: output) }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2048,
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
            let destination = CGImageDestinationCreateWithURL(
                output as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw ShareInput.Failure.unsupported }
        CGImageDestinationAddImage(destination, image, nil)
        guard CGImageDestinationFinalize(destination) else { throw ShareInput.Failure.unsupported }
        let size = try output.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        let total = try ShareInput.totalBytes(staged: staged, adding: size)
        return (try delivery.stage(output, mimeType: "image/jpeg"), total)
    }
}

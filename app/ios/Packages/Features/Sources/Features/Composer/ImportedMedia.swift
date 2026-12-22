import CoreTransferable
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// The source remains available until the outbox finishes copying it into the account's storage.
nonisolated struct ImportedMedia {
    let url: URL
    let mimeType: String
    let release: () -> Void

    /// The files that can be chosen: what the server takes, and HEIC, which ``convert(_:temporary:)`` makes a JPEG.
    static let images: [UTType] = [.jpeg, .png, .gif, .webP, .heic, .heif]
    static let everything: [UTType] =
        images + [.mpeg4Movie, .quickTimeMovie, .mp3, .mpeg4Audio]
        + ["webm", "ogg", "oga"].compactMap { UTType(filenameExtension: $0) }

    /// The file at `url`, as a JPEG when it is a HEIC picture.
    @concurrent static func convert(_ url: URL, temporary: Bool) async throws -> ImportedMedia {
        guard ["heic", "heif"].contains(url.pathExtension.lowercased()) else {
            return try ImportedMedia(url: url, temporary: temporary)
        }
        let scoped = !temporary && url.startAccessingSecurityScopedResource()
        defer {
            if scoped { url.stopAccessingSecurityScopedResource() }
            if temporary { try? FileManager.default.removeItem(at: url) }
        }
        let copy = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
            .appendingPathExtension("jpg")
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), CGImageSourceGetCount(source) > 0,
            let output = CGImageDestinationCreateWithURL(copy as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw CocoaError(.fileReadCorruptFile) }
        let quality = [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary
        CGImageDestinationAddImageFromSource(output, source, CGImageSourceGetPrimaryImageIndex(source), quality)
        guard CGImageDestinationFinalize(output) else { throw CocoaError(.fileWriteUnknown) }
        return try ImportedMedia(url: copy, temporary: true)
    }

    init(url: URL, temporary: Bool) throws {
        let scoped = !temporary && url.startAccessingSecurityScopedResource()
        let release = {
            if scoped { url.stopAccessingSecurityScopedResource() }
            if temporary { try? FileManager.default.removeItem(at: url) }
        }
        self.url = url
        self.release = release
        switch url.pathExtension.lowercased() {
        case "jpg", "jpeg": mimeType = "image/jpeg"
        case "png": mimeType = "image/png"
        case "gif": mimeType = "image/gif"
        case "webp": mimeType = "image/webp"
        case "mov": mimeType = "video/quicktime"
        case "mp4": mimeType = "video/mp4"
        case "webm": mimeType = "video/webm"
        case "mp3": mimeType = "audio/mpeg"
        case "ogg", "oga": mimeType = "audio/ogg"
        case "m4a": mimeType = "audio/mp4"
        default:
            release()
            throw CocoaError(.fileReadUnsupportedScheme)
        }
    }
}

/// Photos owns its transfer URL only for the duration of the importing closure.
nonisolated struct PickedMedia: Transferable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { try copy($0.file) }
        FileRepresentation(importedContentType: .image) { try copy($0.file) }
    }

    private static func copy(_ file: URL) throws -> PickedMedia {
        let url = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
            .appendingPathExtension(file.pathExtension)
        try FileManager.default.copyItem(at: file, to: url)
        return PickedMedia(url: url)
    }
}

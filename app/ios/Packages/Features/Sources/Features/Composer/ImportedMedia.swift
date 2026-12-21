import CoreTransferable
import Foundation
import UniformTypeIdentifiers

/// The source remains available until the outbox finishes copying it into the account's storage.
struct ImportedMedia {
    let url: URL
    let mimeType: String
    let release: () -> Void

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

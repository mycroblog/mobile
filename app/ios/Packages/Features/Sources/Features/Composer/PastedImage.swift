import Foundation
import UIKit
import UniformTypeIdentifiers

/// An image of the clipboard, on its way to a file of the app.
enum PastedImage {
    typealias Load = @MainActor () async throws -> URL

    /// Whether a paste is one of images. An image that comes with text, as a table cell does, is pasted as its text.
    /// One copied from a web page comes with its address, which some apps also offer as text. None of these questions
    /// reads the clipboard, so none of them notifies the person.
    static func isOffered(by pasteboard: UIPasteboard) -> Bool {
        pasteboard.hasImages && (!pasteboard.hasStrings || pasteboard.hasURLs)
    }

    /// The representation to read: one that the server takes or that ``ImportedMedia/convert(_:temporary:)`` turns into
    /// one. A GIF comes first, since a still picture beside it would lose its animation.
    static func type(among identifiers: [String]) -> UTType? {
        let types = identifiers.compactMap { UTType($0) }
        if types.contains(.gif) { return .gif }
        return types.first { ImportedMedia.images.contains($0) }
    }

    /// Starts to read the image at once, while the paste lasts, and gives what waits for its file.
    static func load(_ provider: NSItemProvider) -> Load {
        let (files, answer) = AsyncThrowingStream<URL, any Error>.makeStream()
        if let type = type(among: provider.registeredTypeIdentifiers) {
            _ = provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { @Sendable file, error in
                // The system deletes its file as soon as this returns.
                finish(answer) {
                    guard let file else { throw error ?? CocoaError(.fileReadUnknown) }
                    let copy = temporaryFile(type)
                    try FileManager.default.copyItem(at: file, to: copy)
                    return copy
                }
            }
        } else {
            _ = provider.loadObject(ofClass: UIImage.self) { @Sendable image, error in
                finish(answer) {
                    guard let png = (image as? UIImage)?.pngData() else {
                        throw error ?? CocoaError(.fileReadCorruptFile)
                    }
                    let copy = temporaryFile(.png)
                    try png.write(to: copy, options: .atomic)
                    return copy
                }
            }
        }
        return {
            for try await file in files { return file }
            throw CancellationError()
        }
    }

    private nonisolated static func finish(
        _ answer: AsyncThrowingStream<URL, any Error>.Continuation, _ make: () throws -> URL
    ) {
        do {
            let file = try make()
            // Nobody waits for it any more.
            if case .terminated = answer.yield(file) { try? FileManager.default.removeItem(at: file) }
            answer.finish()
        } catch {
            answer.finish(throwing: error)
        }
    }

    private nonisolated static func temporaryFile(_ type: UTType) -> URL {
        FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
            .appendingPathExtension(type.preferredFilenameExtension ?? "")
    }
}

import Foundation

enum CameraPhoto {
    /// The caller takes ownership only after the write succeeds.
    @concurrent nonisolated static func write(_ jpeg: Data) async throws -> URL {
        guard !jpeg.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        let file = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
            .appendingPathExtension("jpg")
        try jpeg.write(to: file, options: [.atomic, .completeFileProtection])
        return file
    }
}

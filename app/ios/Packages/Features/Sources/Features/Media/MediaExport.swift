import Accessibility
import Domain
import Foundation
import Photos
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The file of a medium, downloaded to be shared or saved.
nonisolated struct MediaFile: Identifiable, Sendable {
    let url: URL
    let kind: MediaKind
    var id: URL { url }

    @concurrent static func download(_ attachment: MediaAttachment) async throws -> MediaFile {
        guard let source = attachment.url else { throw URLError(.badURL) }
        let (file, response) = try await URLSession.shared.download(from: source)
        guard (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true else {
            try? FileManager.default.removeItem(at: file)
            throw URLError(.badServerResponse)
        }
        // A folder of its own keeps the name of the file, which the other app shows.
        let folder = FileManager.default.temporaryDirectory.appending(component: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var name = URL(filePath: response.suggestedFilename ?? source.lastPathComponent).lastPathComponent
        if URL(filePath: name).pathExtension.isEmpty,
            let type = response.mimeType.flatMap({ UTType(mimeType: $0) })?.preferredFilenameExtension
        {
            name += "." + type
        }
        let target = folder.appending(component: name)
        try FileManager.default.moveItem(at: file, to: target)
        return MediaFile(url: target, kind: attachment.kind)
    }

    func remove() { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }

    enum SaveError: Error { case notAllowed }

    /// Adds the file to the photo library, which asks the person the first time.
    @concurrent func saveToPhotos() async throws {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { throw SaveError.notAllowed }
        let type: PHAssetResourceType = kind == .image ? .photo : .video
        let file = url
        // Photos runs the block on a queue of its own.
        try await PHPhotoLibrary.shared().performChanges { @Sendable in
            PHAssetCreationRequest.forAsset().addResource(with: type, fileURL: file, options: nil)
        }
    }
}

/// Shares the medium on screen, or saves a picture or a video to the photo library.
struct MediaExportButtons: View {
    let attachment: MediaAttachment

    @State private var work: Task<Void, Never>?
    @State private var shared: MediaFile?
    @State private var saved = false
    @State private var failed = false
    @State private var notAllowed = false

    var body: some View {
        HStack(spacing: 8) {
            if work != nil { ProgressView().padding(.trailing, 4) }
            if attachment.kind != .audio {
                Button(saved ? "Saved" : "Save to Photos", systemImage: saved ? "checkmark" : "square.and.arrow.down") {
                    export { file in
                        defer { file.remove() }
                        try await file.saveToPhotos()
                        saved = true
                        AccessibilityNotification.Announcement(String(localized: "Saved")).post()
                    }
                }
                .disabled(work != nil || saved)
            }
            Button("Share", systemImage: "square.and.arrow.up") { export { shared = $0 } }
                .disabled(work != nil)
        }
        .labelStyle(.iconOnly)
        .font(.body.weight(.semibold))
        .buttonStyle(.bordered)
        .buttonBorderShape(.circle)
        .controlSize(.large)
        .tint(.white)
        .onDisappear { work?.cancel() }
        .sheet(item: $shared, onDismiss: nil) { file in
            ShareSheet(url: file.url).onDisappear { file.remove() }
        }
        .alert("Could Not Get the File", isPresented: $failed) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Check your connection and the space available on this device, and try again.")
        }
        .alert("Photos Access Unavailable", isPresented: $notAllowed) {
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Allow adding photos in Settings to save media.")
        }
    }

    private func export(_ use: @escaping (MediaFile) async throws -> Void) {
        work = Task {
            defer { work = nil }
            do {
                let file = try await MediaFile.download(attachment)
                guard !Task.isCancelled else { return file.remove() }
                try await use(file)
            } catch MediaFile.SaveError.notAllowed {
                notAllowed = true
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}

private struct ShareSheet: UIViewControllerRepresentable {
    let url: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

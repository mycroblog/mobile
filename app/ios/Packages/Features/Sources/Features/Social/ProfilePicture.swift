import ImageIO
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ProfilePicture: View {
    let header: Bool
    let url: URL?
    @Binding var data: Data?
    @Binding var busy: Bool
    @Binding var error: String?
    @State private var selection: PhotosPickerItem?

    var body: some View {
        VStack(alignment: .leading) {
            if let data, let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: header ? 240 : 80)
            } else if data == nil, let url {
                AsyncImage(url: url) { image in
                    image.resizable().scaledToFill()
                } placeholder: {
                    Color.secondary.opacity(0.1)
                }
                .frame(width: header ? 240 : 80, height: 80)
                .clipped()
            }
            TakePhotoButton { jpeg in
                prepare { try await CameraPhoto.write(jpeg) }
            }
            PhotosPicker(selection: $selection, matching: .images) {
                if header {
                    Label("Change Banner", systemImage: "photo")
                } else {
                    Label("Change Profile Picture", systemImage: "person.crop.circle")
                }
            }
            if let data, !data.isEmpty {
                Button("Undo", systemImage: "arrow.uturn.backward") { self.data = nil }
            }
            if url != nil && data == nil {
                Button("Remove", role: .destructive) { data = Data() }
            } else if data?.isEmpty == true {
                Button("Restore") { data = nil }
            }
        }
        .buttonStyle(.borderless)
        .onChange(of: selection) { _, item in
            guard let item else { return }
            selection = nil
            prepare {
                guard let file = try await item.loadTransferable(type: PickedMedia.self) else {
                    throw CocoaError(.fileReadCorruptFile)
                }
                return file.url
            }
        }
    }

    private func prepare(_ load: @escaping @MainActor () async throws -> URL) {
        guard !busy else { return }
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                let url = try await load()
                data = try await Self.crop(url, ratio: header ? 3 : 1)
            } catch {
                self.error = "Cannot use this image. Choose a smaller picture or a different format."
            }
        }
    }

    @concurrent nonisolated private static func crop(_ url: URL, ratio: Int) async throws -> Data {
        defer { try? FileManager.default.removeItem(at: url) }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2048,
            kCGImageSourceShouldCache: false,
        ]
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
            let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, options as CFDictionary) as? [CFString: Any],
            let width = properties[kCGImagePropertyPixelWidth] as? Int,
            let height = properties[kCGImagePropertyPixelHeight] as? Int,
            width > 0, height > 0, height <= 150_000_000 / width,
            let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
        else { throw CocoaError(.fileReadCorruptFile) }
        let h = min(image.height, image.width / ratio)
        let w = h * ratio
        let rect = CGRect(x: (image.width - w) / 2, y: (image.height - h) / 2, width: w, height: h)
        let bytes = NSMutableData()
        guard h > 0, let cropped = image.cropping(to: rect),
            let output = CGImageDestinationCreateWithData(bytes, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw CocoaError(.fileReadCorruptFile) }
        CGImageDestinationAddImage(output, cropped, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
        guard CGImageDestinationFinalize(output) else { throw CocoaError(.fileWriteUnknown) }
        return bytes as Data
    }
}

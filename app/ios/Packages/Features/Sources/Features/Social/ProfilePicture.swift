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

    @State private var choosing = false
    @ScaledMetric(relativeTo: .body) private var buttonSize: CGFloat = 44

    private var label: LocalizedStringKey { header ? "Change Banner" : "Change Profile Picture" }

    var body: some View {
        Button {
            choosing = true
        } label: {
            Color.secondary.opacity(0.12)
                .aspectRatio(header ? 3 : 1, contentMode: .fit)
                .overlay {
                    MotionImage(url: url, data: data, pixels: header ? 1200 : 256) { Color.clear }
                }
                .clipped()
                .overlay {
                    Image(systemName: "camera.fill")
                        .foregroundStyle(.white)
                        .frame(width: buttonSize, height: buttonSize)
                        .background(.black.opacity(0.55), in: Circle())
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
        .popover(isPresented: $choosing) {
            VStack(alignment: .leading, spacing: 18) {
                PhotosPicker(selection: $selection, matching: .images, preferredItemEncoding: .current) {
                    Label(label, systemImage: "photo")
                }
                TakePhotoButton { jpeg in
                    choosing = false
                    prepare { try await CameraPhoto.write(jpeg) }
                }
                if data != nil {
                    Button("Undo", systemImage: "arrow.uturn.backward") {
                        data = nil
                        choosing = false
                    }
                } else if url != nil {
                    Button("Remove", systemImage: "trash", role: .destructive) {
                        data = Data()
                        choosing = false
                    }
                }
            }
            .padding()
            .presentationCompactAdaptation(.popover)
        }
        .onChange(of: selection) { _, item in
            guard let item else { return }
            choosing = false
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
                self.error = String(localized: "Cannot use this image. Choose a smaller picture or a different format.")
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
        if let type = CGImageSourceGetType(source), type as String == UTType.gif.identifier {
            return try Data(contentsOf: url, options: .mappedIfSafe)
        }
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

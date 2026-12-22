import Domain
import ImageIO
import SwiftUI
import UniformTypeIdentifiers

/// Asks the administrators for a new emoji, or for a new image of `replacing`.
struct EmojiRequestForm: View {
    let tools: any AccountTools
    let replacing: OwnEmoji?
    let submitted: (EmojiRequest) -> Void
    @State private var shortcode = ""
    @State private var choosing = false
    @State private var image: EmojiFile?
    @State private var problem: EmojiFile.Problem?
    @State private var limit: Int64?
    @ScaledMetric(relativeTo: .title) private var side: CGFloat = 96

    private var request: EmojiSubmission? {
        EmojiSubmission(shortcode: replacing?.shortcode ?? shortcode, replacing: replacing?.id)
    }

    private var tooLarge: Bool {
        guard let image, let limit else { return false }
        return Int64(image.data.count) > limit
    }

    var body: some View {
        SettingsSheet(
            title: replacing == nil ? "Request Emoji" : "Request Image Change", confirm: "Submit",
            changed: image != nil || !shortcode.isEmpty, valid: image != nil && !tooLarge && request != nil,
            save: submit
        ) {
            Section {
                if let replacing {
                    LabeledContent("Shortcode") { Text(verbatim: replacing.shortcode) }
                } else {
                    TextField("Shortcode", text: $shortcode)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                }
            } footer: {
                if replacing == nil {
                    Text("Use 2–30 letters A–Z, digits or underscores.")
                        .foregroundStyle(
                            shortcode.isEmpty || request != nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.red))
                }
            }
            Section {
                if let image {
                    MotionImage(url: nil, data: image.data, pixels: 360, mode: .fit) { ProgressView() }
                        .frame(width: side, height: side)
                        .frame(maxWidth: .infinity)
                        .accessibilityLabel("Chosen Image")
                }
                Button(image == nil ? "Choose Image" : "Choose Another Image", systemImage: "photo") { choosing = true }
                if let problem {
                    Text(problem.message).foregroundStyle(.red)
                } else if tooLarge, let limit {
                    Text("The file is larger than \(size(limit)), the most this server takes.").foregroundStyle(.red)
                }
            } footer: {
                if let limit {
                    Text("PNG, GIF or WebP, up to 1,024 pixels on each side and \(size(limit)).")
                } else {
                    Text(
                        "PNG, GIF or WebP, up to 1,024 pixels on each side. The server also limits the size of the file."
                    )
                }
            }
        }
        .task { limit = try? await tools.emojiImageLimit() }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.png, .gif, .webP]) { result in
            guard let url = try? result.get() else { return }
            Task {
                do throws(EmojiFile.Problem) {
                    image = try await EmojiFile.read(url)
                    problem = nil
                } catch { problem = error }
            }
        }
    }

    private func size(_ bytes: Int64) -> String { bytes.formatted(.byteCount(style: .file)) }

    private func submit() async throws {
        guard let image, let request else { return }
        submitted(try await tools.submitEmoji(request, data: image.data, mime: image.mime))
    }
}

/// An image file that the server may take as an emoji.
nonisolated struct EmojiFile: Sendable {
    enum Problem: Error {
        case unreadable, wrongType, tooLarge

        var message: LocalizedStringKey {
            switch self {
            case .unreadable: "Could not read the image."
            case .wrongType: "Choose a PNG, GIF or WebP image."
            case .tooLarge: "The image is larger than 1,024 pixels on a side."
            }
        }
    }

    static let maxSide = 1024
    let data: Data
    let mime: String

    init(_ data: Data) throws(Problem) {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
            let type = CGImageSourceGetType(source).flatMap({ UTType($0 as String) }),
            let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
            let width = properties[kCGImagePropertyPixelWidth] as? Int,
            let height = properties[kCGImagePropertyPixelHeight] as? Int
        else { throw .unreadable }
        guard [.png, .gif, .webP].contains(type), let mime = type.preferredMIMEType else { throw .wrongType }
        guard max(width, height) <= Self.maxSide else { throw .tooLarge }
        self.data = data
        self.mime = mime
    }

    @concurrent static func read(_ url: URL) async throws(Problem) -> Self {
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 32 * 1024 * 1024,
            let data = try? Data(contentsOf: url)
        else { throw .unreadable }
        return try Self(data)
    }
}

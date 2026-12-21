import Domain
import SwiftUI
import UniformTypeIdentifiers

struct EmojiRequestForm: View {
    let tools: any AccountTools
    let item: AccountItem
    let replacing: Bool
    let submitted: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var shortcode = ""
    @State private var choosing = false
    @State private var image: URL?
    @State private var busy = false
    @State private var failed = false

    private var request: EmojiSubmission? {
        EmojiSubmission(shortcode: shortcode, replacing: replacing ? item.target : nil)
    }

    var body: some View {
        NavigationStack {
            Form {
                if replacing {
                    Text(verbatim: item.title)
                } else {
                    TextField("Shortcode", text: $shortcode)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Text("Use 2–30 letters A–Z, digits or underscores.").font(.footnote)
                }
                Button("Choose PNG, GIF or WebP") { choosing = true }
                if let image { Text(verbatim: image.lastPathComponent) }
                if failed {
                    Text("Could not submit the image. Check the file and shortcode or try again later.")
                        .foregroundStyle(.red)
                }
                if busy { ProgressView() }
            }
            .navigationTitle("Emoji Request")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Submit") { Task { await submit() } }.disabled(image == nil || request == nil)
                }
            }
            .disabled(busy)
            .fileImporter(isPresented: $choosing, allowedContentTypes: [.png, .gif, .webP]) { result in
                image = try? result.get()
                failed = image == nil
            }
        }
        .interactiveDismissDisabled(busy)
    }

    private func submit() async {
        guard let image, let request, !busy else { return }
        busy = true
        failed = false
        defer { busy = false }
        do {
            let (data, mime) = try await Self.read(image)
            try await tools.submitEmoji(request, data: data, mime: mime)
            submitted()
        } catch { failed = true }
    }

    @concurrent private static func read(_ url: URL) async throws -> (Data, String) {
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }
        let values = try url.resourceValues(forKeys: [.contentTypeKey, .fileSizeKey])
        guard let mime = values.contentType?.preferredMIMEType,
            ["image/gif", "image/png", "image/webp"].contains(mime),
            let size = values.fileSize, size > 0, size <= 32 * 1024 * 1024
        else { throw TimelineLoadError.invalidAnswer }
        return (try Data(contentsOf: url, options: .mappedIfSafe), mime)
    }
}

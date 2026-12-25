import SwiftUI
import Testing
import UIKit
import UniformTypeIdentifiers

@testable import Features

@MainActor
struct PastedImageTests {
    private let picture = UIGraphicsImageRenderer(size: CGSize(width: 4, height: 4)).image {
        UIColor.red.setFill()
        $0.fill(CGRect(x: 0, y: 0, width: 4, height: 4))
    }

    private func withPasteboard(_ items: [[String: Any]], _ body: (UIPasteboard) throws -> Void) rethrows {
        let pasteboard = UIPasteboard.withUniqueName()
        defer { UIPasteboard.remove(withName: pasteboard.name) }
        pasteboard.items = items
        try body(pasteboard)
    }

    @Test func textWinsOverAnImageOfItButNotTheAddressOfAnImage() throws {
        let png = try #require(picture.pngData())
        let image: [String: Any] = [UTType.png.identifier: png]
        let text: [String: Any] = [UTType.utf8PlainText.identifier: "Words"]
        withPasteboard([image]) { #expect(PastedImage.isOffered(by: $0)) }
        withPasteboard([text]) { #expect(!PastedImage.isOffered(by: $0)) }
        withPasteboard([image.merging(text) { $1 }]) { #expect(!PastedImage.isOffered(by: $0)) }
        let address: [String: Any] = [UTType.url.identifier: URL(string: "https://example.org/a.png")!]
        withPasteboard([image.merging(address) { $1 }]) { #expect(PastedImage.isOffered(by: $0)) }
    }

    @Test func theRepresentationIsOneThatCanBeSent() {
        #expect(PastedImage.type(among: ["public.png", "com.compuserve.gif"]) == .gif)
        #expect(PastedImage.type(among: ["public.tiff", "public.heic", "public.jpeg"]) == .heic)
        #expect(PastedImage.type(among: ["public.tiff"]) == nil)
    }

    @Test func aPasteHandsOverEveryImageInOrderOnlyWhereItMay() throws {
        let png = try #require(picture.pngData())
        let jpeg = try #require(picture.jpegData(compressionQuality: 1))
        withPasteboard([[UTType.png.identifier: png], [UTType.jpeg.identifier: jpeg]]) { pasteboard in
            let view = PastingTextView()
            view.pasteboard = pasteboard
            var pasted: [[NSItemProvider]] = []
            view.pasteImages = { pasted.append($0) }
            #expect(!view.canPerformAction(#selector(UIResponder.paste(_:)), withSender: nil))
            view.paste(nil)
            #expect(pasted.isEmpty)
            view.canPasteImages = true
            #expect(view.canPerformAction(#selector(UIResponder.paste(_:)), withSender: nil))
            view.paste(nil)
            #expect(pasted.count == 1)
            #expect(
                pasted.first?.map { PastedImage.type(among: $0.registeredTypeIdentifiers) } == [.png, .jpeg])
            #expect(view.text.isEmpty)
        }
    }

    @Test func anImageBecomesAFileOfItsOwnType() async throws {
        let png = try #require(picture.pngData())
        let provider = NSItemProvider(item: png as NSData, typeIdentifier: UTType.png.identifier)
        let file = try await PastedImage.load(provider)()
        defer { try? FileManager.default.removeItem(at: file) }
        #expect(file.pathExtension == "png")
        #expect(try Data(contentsOf: file) == png)
    }

    @Test func anImageInAnotherFormatBecomesAPNG() async throws {
        let tiff = NSMutableData()
        let output = try #require(
            CGImageDestinationCreateWithData(tiff, UTType.tiff.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(output, try #require(picture.cgImage), nil)
        #expect(CGImageDestinationFinalize(output))
        let provider = NSItemProvider(item: tiff, typeIdentifier: UTType.tiff.identifier)
        let file = try await PastedImage.load(provider)()
        defer { try? FileManager.default.removeItem(at: file) }
        #expect(file.pathExtension == "png")
        #expect(UIImage(contentsOfFile: file.path) != nil)
    }

    @Test(arguments: [
        ("", "abc", 0, 0, "abc"), ("abc", "", 0, 3, ""), ("ab", "a😀b", 1, 0, "😀"),
        ("a👩‍👧b", "a👩‍👦b", 1, 5, "👩‍👦"), ("aaa", "aa", 2, 1, ""), ("same", "same", 4, 0, ""),
    ])
    func aChangeCoversOnlyWhatDiffers(old: String, new: String, at: Int, length: Int, replacement: String) {
        let change = TextChange(from: old, to: new)
        #expect(change.range == NSRange(location: at, length: length))
        #expect(change.replacement == replacement)
        #expect((old as NSString).replacingCharacters(in: change.range, with: change.replacement) == new)
    }

    @Test func theViewAndTheScreenKeepTheSameTextAndSelection() {
        var text = "Hello"
        var selection: TextSelection?
        let screen = PostTextView(
            text: Binding(get: { text }, set: { text = $0 }),
            selection: Binding(get: { selection }, set: { selection = $0 }),
            isFocused: .constant(false), minHeight: 0, canPasteImages: false, pasteImages: { _ in })
        let coordinator = screen.makeCoordinator()
        let view = PastingTextView()
        view.delegate = coordinator

        coordinator.show(text, selection, in: view)
        #expect(view.text == "Hello")
        #expect(selection == nil)

        view.selectedRange = NSRange(location: 5, length: 0)
        view.insertText(" 😀")
        #expect(text == "Hello 😀")
        #expect(selection == TextSelection(insertionPoint: text.endIndex))

        text = "Hey 😀"
        selection = TextSelection(insertionPoint: text.index(text.startIndex, offsetBy: 3))
        coordinator.show(text, selection, in: view)
        #expect(view.text == "Hey 😀")
        #expect(view.selectedRange == NSRange(location: 3, length: 0))
    }
}

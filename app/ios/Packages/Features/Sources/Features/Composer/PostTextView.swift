import SwiftUI
import UIKit

/// The text of a post, as high as what it holds, so that the screen around it scrolls as a whole.
///
/// SwiftUI's `TextEditor` takes only text from the clipboard: the views that receive a paste of images need iOS 27.
struct PostTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var selection: TextSelection?
    /// Whether the keyboard writes here.
    @Binding var isFocused: Bool
    let minHeight: CGFloat
    let canPasteImages: Bool
    let pasteImages: ([NSItemProvider]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> PastingTextView {
        let view = PastingTextView()
        view.delegate = context.coordinator
        view.isScrollEnabled = false
        view.backgroundColor = .clear
        view.font = .preferredFont(forTextStyle: .title3)
        view.adjustsFontForContentSizeCategory = true
        view.textContainerInset = UIEdgeInsets(top: 8, left: 0, bottom: 8, right: 0)
        view.textContainer.lineFragmentPadding = 5
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.accessibilityLabel = String(localized: "Post text")
        view.accessibilityIdentifier = "post-text"
        view.text = text
        return view
    }

    func updateUIView(_ view: PastingTextView, context: Context) {
        let coordinator = context.coordinator
        coordinator.parent = self
        view.canPasteImages = canPasteImages
        view.pasteImages = pasteImages
        let enabled = context.environment.isEnabled
        if view.isEditable != enabled { view.isEditable = enabled }
        coordinator.show(text, selection, in: view)
        view.wantsFocus = isFocused
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: PastingTextView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite, width > 0 else { return nil }
        let fitting = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        return CGSize(width: width, height: max(minHeight, fitting.height))
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: PostTextView
        /// Whether the change comes from the screen, which knows it already.
        private var showing = false

        init(_ parent: PostTextView) { self.parent = parent }

        /// Brings the view to what the screen holds. What was typed is there already, and is left alone: to set it again
        /// would end the composition of an input method.
        func show(_ text: String, _ selection: TextSelection?, in view: UITextView) {
            showing = true
            defer { showing = false }
            if view.text != text {
                view.unmarkText()
                let change = TextChange(from: view.text, to: text)
                // Unlike a new `text`, a replacement can be undone.
                if let start = view.position(from: view.beginningOfDocument, offset: change.range.location),
                    let end = view.position(from: start, offset: change.range.length),
                    let range = view.textRange(from: start, to: end)
                {
                    view.replace(range, withText: change.replacement)
                }
                if view.text != text { view.text = text }
                view.invalidateIntrinsicContentSize()
            }
            guard view.markedTextRange == nil, case .selection(let range)? = selection?.indices,
                range.upperBound <= text.endIndex
            else { return }
            let selected = NSRange(range, in: text)
            if view.selectedRange != selected { view.selectedRange = selected }
        }

        private func publish(_ view: UITextView) {
            guard !showing else { return }
            // The indices of a bridged string count in another encoding than those of the draft.
            var text = view.text ?? ""
            text.makeContiguousUTF8()
            if parent.text != text { parent.text = text }
            guard let range = Range(view.selectedRange, in: text) else { return }
            let selection = TextSelection(range: range)
            if parent.selection != selection { parent.selection = selection }
        }

        func textViewDidChange(_ view: UITextView) {
            publish(view)
            (view as? PastingTextView)?.followCursor()
        }

        func textViewDidChangeSelection(_ view: UITextView) {
            publish(view)
            if !showing, view.isFirstResponder { (view as? PastingTextView)?.followCursor() }
        }

        func textViewDidBeginEditing(_ view: UITextView) {
            (view as? PastingTextView)?.focusChanged(true)
            if !parent.isFocused { parent.isFocused = true }
        }

        func textViewDidEndEditing(_ view: UITextView) {
            (view as? PastingTextView)?.focusChanged(false)
            if parent.isFocused { parent.isFocused = false }
        }
    }
}

/// The one replacement that turns a text into another, in the UTF-16 units of UIKit.
nonisolated struct TextChange: Equatable {
    let range: NSRange
    let replacement: String

    init(from old: String, to new: String) {
        let prefix = zip(old, new).prefix { $0 == $1 }.count
        let oldRest = old.dropFirst(prefix)
        let newRest = new.dropFirst(prefix)
        let suffix = zip(oldRest.reversed(), newRest.reversed()).prefix { $0 == $1 }.count
        range = NSRange(
            location: old.prefix(prefix).utf16.count, length: oldRest.dropLast(suffix).utf16.count)
        replacement = String(newRest.dropLast(suffix))
    }
}

/// A text view whose paste command also takes images.
final class PastingTextView: UITextView {
    var canPasteImages = false
    var pasteImages: ([NSItemProvider]) -> Void = { _ in }
    var pasteboard = UIPasteboard.general

    /// The focus that the screen asks for. Only a change of it moves the focus.
    var wantsFocus = false {
        didSet { if wantsFocus != oldValue { moveFocus() } }
    }
    private var followsCursor = false

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(paste(_:)), PastedImage.isOffered(by: pasteboard) {
            return isEditable && canPasteImages
        }
        return super.canPerformAction(action, withSender: sender)
    }

    override func paste(_ sender: Any?) {
        guard PastedImage.isOffered(by: pasteboard) else { return super.paste(sender) }
        guard isEditable, canPasteImages else { return }
        let images = pasteboard.itemProviders.filter { $0.canLoadObject(ofClass: UIImage.self) }
        if !images.isEmpty { pasteImages(images) }
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil, wantsFocus { moveFocus() }
    }

    /// Records a focus that the person or the system moved.
    func focusChanged(_ focused: Bool) { wantsFocus = focused }

    private func moveFocus() {
        guard window != nil, wantsFocus != isFirstResponder else { return }
        // A change of the first responder calls back into the state of the screen, which may be updating now.
        Task { [weak self] in
            guard let self, window != nil, wantsFocus != isFirstResponder else { return }
            if wantsFocus { becomeFirstResponder() } else { resignFirstResponder() }
        }
    }

    /// Scrolls the screen to the cursor, once the view has the height of its text.
    func followCursor() {
        followsCursor = true
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard followsCursor, isFirstResponder, let end = selectedTextRange?.end else { return }
        let caret = caretRect(for: end)
        guard caret.maxY <= bounds.height, !caret.isInfinite, !caret.isNull else { return }
        followsCursor = false
        var ancestor = superview
        while let view = ancestor, !(view is UIScrollView) { ancestor = view.superview }
        guard let screen = ancestor as? UIScrollView else { return }
        screen.scrollRectToVisible(convert(caret.insetBy(dx: 0, dy: -8), to: screen), animated: false)
    }
}

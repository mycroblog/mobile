import SwiftUI
import UIKit

/// One entry of an ``ActionMenu``: values only, so that two menus can be compared.
nonisolated struct ActionMenuItem<Choice: Hashable>: Equatable {
    let choice: Choice
    let title: String
    var symbol: String?
    var destructive = false
    var enabled = true
    var identifier: String?
    /// Shares this link in place of telling the screen of the choice.
    var link: URL?
}

/// A button that opens a menu, whose groups the system parts with lines.
///
/// The system replaces what an open menu shows whenever it is given another menu, and scrolls it back to its top. A
/// SwiftUI `Menu` gives it another one each time the view around it is made again, which a row of a live timeline is
/// all the time. This one does only when its items differ.
struct ActionMenu<Choice: Hashable>: UIViewRepresentable {
    let label: String
    var symbol = "ellipsis"
    var textStyle = UIFont.TextStyle.subheadline
    var identifier: String?
    /// With one, the menu shows no button and takes no touch: it lies behind a view and opens when asked.
    var opener: ActionMenuOpener?
    let groups: [[ActionMenuItem<Choice>]]
    let choose: (Choice) -> Void

    final class Coordinator {
        var shown: [[ActionMenuItem<Choice>]] = []
        /// What the screen does with a choice as it is now, not as it was when the menu opened.
        var choose: (Choice) -> Void = { _ in }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIButton {
        var configuration = UIButton.Configuration.plain()
        if opener == nil {
            configuration.image = UIImage(systemName: symbol)
            configuration.preferredSymbolConfigurationForImage = UIImage.SymbolConfiguration(textStyle: textStyle)
            configuration.baseForegroundColor = .secondaryLabel
        }
        configuration.contentInsets = .zero
        let button = MenuButton(configuration: configuration, primaryAction: nil)
        button.showsMenuAsPrimaryAction = true
        button.accessibilityLabel = label
        button.accessibilityIdentifier = identifier
        if let opener {
            button.takesTouches = false
            button.isAccessibilityElement = false
            opener.button = button
        }
        return button
    }

    func updateUIView(_ button: UIButton, context: Context) {
        let coordinator = context.coordinator
        coordinator.choose = choose
        let enabled = context.environment.isEnabled
        if button.isEnabled != enabled { button.isEnabled = enabled }
        guard button.menu == nil || coordinator.shown != groups else { return }
        coordinator.shown = groups
        button.menu = UIMenu(
            children: groups.filter { !$0.isEmpty }.map { group in
                UIMenu(options: .displayInline, children: group.map { action(for: $0, of: button, coordinator) })
            })
    }

    /// The room that SwiftUI gives it: the frame around it is the target.
    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UIButton, context: Context) -> CGSize? {
        proposal.replacingUnspecifiedDimensions(by: CGSize(width: 44, height: 44))
    }

    private func action(
        for item: ActionMenuItem<Choice>, of button: UIButton, _ coordinator: Coordinator
    ) -> UIAction {
        var attributes: UIMenuElement.Attributes = []
        if item.destructive { attributes.insert(.destructive) }
        if !item.enabled { attributes.insert(.disabled) }
        let action = UIAction(
            title: item.title, image: item.symbol.flatMap { UIImage(systemName: $0) }, attributes: attributes
        ) { [weak button, weak coordinator] _ in
            if let link = item.link, let button { share(link, from: button) } else { coordinator?.choose(item.choice) }
        }
        action.accessibilityIdentifier = item.identifier
        return action
    }
}

/// Opens a menu that lies behind a view, and shares from there.
final class ActionMenuOpener {
    fileprivate weak var button: MenuButton?

    /// Opens the menu at `place` of the view it lies behind, or at its middle.
    func open(at place: CGPoint? = nil) {
        button?.attachment = place
        button?.performPrimaryAction()
    }

    func share(_ link: URL) {
        if let button { Features.share(link, from: button) }
    }
}

/// A button whose menu can come out of another place than its middle, and which can leave every touch to the views
/// around it.
private final class MenuButton: UIButton {
    var attachment: CGPoint?
    var takesTouches = true

    override func menuAttachmentPoint(for configuration: UIContextMenuConfiguration) -> CGPoint {
        attachment ?? super.menuAttachmentPoint(for: configuration)
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        takesTouches && super.point(inside: point, with: event)
    }
}

@MainActor private func share(_ link: URL, from button: UIButton) {
    var responder: UIResponder? = button
    while let current = responder, !(current is UIViewController) { responder = current.next }
    guard let screen = responder as? UIViewController else { return }
    let sheet = UIActivityViewController(activityItems: [link], applicationActivities: nil)
    sheet.popoverPresentationController?.sourceView = button
    screen.present(sheet, animated: true)
}

// The text size of the app on this device, which the share extension follows too.
import UIKit

/// The text size of the system, or one of its usual steps in place of it.
public enum TextSize: String, Sendable, CaseIterable {
    case system
    case small
    case standard
    case large
    case extraLarge

    public static let key = "display.textSize"

    /// Where the choice is kept: the defaults that the app and its extensions share.
    public static var defaults: UserDefaults { UserDefaults(suiteName: "group.dev.mycroblog.app") ?? .standard }

    public static func chosen(in defaults: UserDefaults = Self.defaults) -> TextSize {
        defaults.string(forKey: key).flatMap(TextSize.init(rawValue:)) ?? .system
    }

    var category: UIContentSizeCategory? {
        switch self {
        case .system: nil
        case .small: .small
        case .standard: .large
        case .large: .extraLarge
        case .extraLarge: .extraExtraExtraLarge
        }
    }

    /// Sets the size of everything under a scene or a window. A sheet, an alert and a menu are presented outside the
    /// SwiftUI view that opens them, and take their size from there.
    @MainActor public func apply(to environment: some TextSizeOverriding) {
        if let category {
            environment.traitOverrides.preferredContentSizeCategory = category
        } else if environment.traitOverrides.contains(UITraitPreferredContentSizeCategory.self) {
            environment.traitOverrides.remove(UITraitPreferredContentSizeCategory.self)
        }
    }
}

/// What can give the views under it traits of their own.
@MainActor public protocol TextSizeOverriding: AnyObject {
    var traitOverrides: UITraitOverrides { get set }
}

extension UIWindowScene: TextSizeOverriding {}
extension UIView: TextSizeOverriding {}

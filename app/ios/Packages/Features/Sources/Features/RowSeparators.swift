import SwiftUI

extension View {
    /// Grouped menus follow the row margins, independent of any icon, avatar or nested text.
    func menuRowSeparator() -> some View {
        alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
    }

    /// A feed boundary belongs to the whole row, outside its content margins and swipe actions.
    func feedRowSeparator(selected: Bool = false) -> some View {
        listRowSeparator(.hidden)
            .listRowBackground(
                (selected ? Color.accentColor.opacity(0.12) : Color.clear)
                    .overlay(alignment: .bottom) { Divider().accessibilityHidden(true) }
                    .allowsHitTesting(false)
            )
    }
}

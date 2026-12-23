import SwiftUI

/// A list whose lines all start at the margin of the row. The system starts the line of a row at its first text, behind
/// a picture or an icon. `scripts/check/run.sh ios-layout` refuses a plain `List` or `Form`, so no row can forget it.
struct AlignedList<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        List { content.menuRowSeparator() }.readableMargins()
    }
}

/// A form whose lines all start at the margin of the row, as those of `AlignedList` do.
struct AlignedForm<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        Form { content.menuRowSeparator() }.readableMargins()
    }
}

import SwiftUI

extension View {
    /// Keeps the content of a scroll view in one column in the middle, so that lines stay readable in a wide window
    /// while the whole width scrolls (ADR-0009 §2).
    func readableColumn() -> some View { modifier(ReadableColumn()) }

    /// Keeps the rows of a list or a form in the same column. The list keeps its own margins where it is narrower.
    func readableMargins() -> some View { modifier(ReadableMargins()) }
}

/// The column that the reader reads in.
nonisolated enum ReadableWidth {
    /// The widest that it runs at the standard text size.
    static let standard: CGFloat = 640
    /// The least margin worth setting: a list has about as much of its own.
    private static let least: CGFloat = 20

    /// The margin at each side that centres a column of `column` in `container`, or nil when the column fills it.
    static func margin(of column: CGFloat, in container: CGFloat) -> CGFloat? {
        let margin = (container - column) / 2
        return margin > least ? margin : nil
    }
}

private struct ReadableColumn: ViewModifier {
    @ScaledMetric(relativeTo: .body) private var width = ReadableWidth.standard

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: width)
            .frame(maxWidth: .infinity)
    }
}

/// The room that a list has, as its view is laid out: the width leaves out the insets of the safe area.
nonisolated struct ListRoom: Equatable {
    var width: CGFloat = 0
    var leading: CGFloat = 0
    var trailing: CGFloat = 0

    /// The margins that centre a column of `column` in the safe area, or nil for those of the list. A list measures the
    /// margins it is given from the edges of its view, so that they hold the insets too: without them its rows run under
    /// a sidebar (#265).
    func margins(of column: CGFloat) -> (leading: CGFloat, trailing: CGFloat)? {
        ReadableWidth.margin(of: column, in: width).map { ($0 + leading, $0 + trailing) }
    }
}

private struct ReadableMargins: ViewModifier {
    @ScaledMetric(relativeTo: .body) private var width = ReadableWidth.standard
    @State private var room = ListRoom()
    @State private var height = ListHeight()

    func body(content: Content) -> some View {
        let margins = room.margins(of: width)
        content
            .contentMargins(.leading, margins?.leading, for: .scrollContent)
            .contentMargins(.trailing, margins?.trailing, for: .scrollContent)
            .onGeometryChange(for: ListRoom.self) {
                ListRoom(
                    width: $0.size.width, leading: $0.safeAreaInsets.leading, trailing: $0.safeAreaInsets.trailing)
            } action: {
                room = $0
            }
            .onGeometryChange(for: CGFloat.self) {
                $0.size.height
            } action: { [height] in
                height.value = $0
            }
            .environment(\.listHeight, height)
    }
}

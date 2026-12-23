import SwiftUI

extension View {
    /// Keeps the content of a scroll view in one column in the middle, so that lines stay readable in a wide window
    /// while the whole width scrolls (ADR-0009 §2).
    func readableColumn() -> some View { modifier(ReadableColumn()) }

    /// Keeps the rows of a list or a form in the same column. The list keeps its own margins where it is narrower.
    func readableMargins() -> some View { modifier(ReadableMargins()) }
}

/// The column that the reader reads in.
enum ReadableWidth {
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

private struct ReadableMargins: ViewModifier {
    @ScaledMetric(relativeTo: .body) private var width = ReadableWidth.standard
    @State private var container: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .contentMargins(.horizontal, ReadableWidth.margin(of: width, in: container), for: .scrollContent)
            .onGeometryChange(for: CGFloat.self) {
                $0.size.width
            } action: {
                container = $0
            }
    }
}

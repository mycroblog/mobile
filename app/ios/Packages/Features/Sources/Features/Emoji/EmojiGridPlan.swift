import CoreGraphics
import Foundation

/// Where everything in the grid of the picker is, by arithmetic alone: cells of one size under headings of one height.
/// Nothing in it grows with the number of emoji, only with the number of sections.
nonisolated struct EmojiGridPlan: Equatable, Sendable {
    struct Shelf: Equatable, Sendable {
        var count: Int
        /// Whether a heading stands above it in the grid.
        var titled: Bool
    }

    let width: CGFloat
    let shelves: [Shelf]
    let columns: Int
    let cell: CGSize
    private let header: CGFloat
    /// The room left of the first column.
    private let margin: CGFloat
    /// The top of each section, and below the last one the height of all.
    private let tops: [CGFloat]

    static let inset: CGFloat = 8

    /// - Parameters:
    ///   - side: The least width of a cell, and its height.
    ///   - scale: The pixels of a point, so that every cell starts at a pixel.
    init(width: CGFloat, shelves: [Shelf], side: CGFloat, header: CGFloat, scale: CGFloat = 1) {
        let room = max(side, width - 2 * Self.inset)
        let columns = max(1, Int(room / side))
        let across = (room / CGFloat(columns) * scale).rounded(.down) / scale
        self.width = width
        self.shelves = shelves
        self.columns = columns
        self.header = header
        cell = CGSize(width: across, height: side)
        margin = max(0, ((width - across * CGFloat(columns)) / 2 * scale).rounded(.down) / scale)
        var tops: [CGFloat] = [0]
        for shelf in shelves {
            let rows = (shelf.count + columns - 1) / columns
            tops.append(tops[tops.count - 1] + (shelf.titled ? header : 0) + CGFloat(rows) * side)
        }
        self.tops = tops
    }

    static let empty = EmojiGridPlan(width: 0, shelves: [], side: 44, header: 0)

    var height: CGFloat { tops[tops.count - 1] }

    /// Where the cells of `section` start.
    private func body(of section: Int) -> CGFloat { tops[section] + (shelves[section].titled ? header : 0) }

    /// The last section that starts at `y` or above, or nil when there is none.
    func section(at y: CGFloat) -> Int? {
        guard !shelves.isEmpty else { return nil }
        var low = 0
        var high = shelves.count - 1
        while low < high {
            let middle = (low + high + 1) / 2
            if tops[middle] <= y { low = middle } else { high = middle - 1 }
        }
        return low
    }

    /// The section to mark as the one in view: its heading is the last at or above the top tenth of what is seen.
    /// At the very top it is the first, however short that is.
    func current(offset: CGFloat, height: CGFloat) -> Int? { section(at: offset > 0 ? offset + height / 10 : 0) }

    func sections(in rect: CGRect) -> Range<Int> {
        guard rect.maxY > 0, rect.minY < height, let first = section(at: rect.minY),
            let last = section(at: rect.maxY.nextDown)
        else { return 0..<0 }
        return first..<(last + 1)
    }

    /// The cells of `section` that `rect` touches.
    func items(of section: Int, in rect: CGRect) -> Range<Int> {
        let count = shelves[section].count
        let rows = (rect.minY - body(of: section)) / cell.height..<(rect.maxY - body(of: section)) / cell.height
        // Kept within the section before it becomes an Int, as a rect may be as large as numbers go.
        let limit = CGFloat(count)
        let first = min(count, Int(min(max(0, rows.lowerBound.rounded(.down)), limit)) * columns)
        let end = min(count, Int(min(max(0, rows.upperBound.rounded(.up)), limit)) * columns)
        return first..<max(first, end)
    }

    func frame(of item: Int, in section: Int) -> CGRect {
        CGRect(
            x: margin + CGFloat(item % columns) * cell.width,
            y: body(of: section) + CGFloat(item / columns) * cell.height, width: cell.width, height: cell.height)
    }

    func headerFrame(of section: Int) -> CGRect? {
        shelves[section].titled ? CGRect(x: 0, y: tops[section], width: width, height: header) : nil
    }

    /// The offset that shows the start of `section`. A `height` of what is seen keeps the end of the grid at its foot.
    func offset(of section: Int, height: CGFloat) -> CGFloat { min(tops[section], max(0, self.height - height)) }

    /// The offset at which this plan shows the emoji that `old` had at the top at `offset`, which are in `section` here.
    func offset(keeping offset: CGFloat, of oldSection: Int, in old: EmojiGridPlan, as section: Int) -> CGFloat {
        let rows = (offset - old.body(of: oldSection)) / old.cell.height
        // Above its first row, only the heading was in view.
        guard rows > 0 else { return tops[section] + (offset - old.tops[oldSection]) }
        let row = (rows * CGFloat(old.columns) / CGFloat(columns)).rounded(.down)
        let part = columns == old.columns ? rows - row : 0
        return min(body(of: section) + (row + part) * cell.height, tops[section + 1])
    }
}

/// Whether the grid passes too fast for its pictures to be worth asking for.
nonisolated struct ScrollPace: Sendable {
    /// Heights of the grid in a second: what is seen changes this often.
    static let limit: CGFloat = 4
    private var last: (offset: CGFloat, time: TimeInterval)?

    mutating func isHasty(at offset: CGFloat, height: CGFloat, time: TimeInterval) -> Bool {
        defer { last = (offset, time) }
        guard let last, time > last.time, height > 0 else { return false }
        return abs(offset - last.offset) / height / CGFloat(time - last.time) > Self.limit
    }

    mutating func rest() { last = nil }
}

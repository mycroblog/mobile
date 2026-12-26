import Domain
import Observation
import SwiftUI

/// Frames use the enclosing scroll view's coordinates. Its content inset is the sole
/// origin of the unobscured viewport; a safe-area inset is not an additional offset.
@Observable
final class PostListGeometry {
    enum Adjustment: Equatable {
        case locate(String)
        case offset(CGFloat)
    }

    @ObservationIgnored var frames: [String: CGRect] = [:]
    @ObservationIgnored var inset: CGFloat = 0
    @ObservationIgnored var offset: CGFloat = 0
    @ObservationIgnored var height: CGFloat = .infinity
    @ObservationIgnored private var contentHeight: CGFloat = .infinity
    @ObservationIgnored private var active = false
    @ObservationIgnored private var initialized = false
    @ObservationIgnored private var interacting = false
    @ObservationIgnored private var scrolled = false
    @ObservationIgnored private var animatingFrom: CGFloat?
    @ObservationIgnored private var reachedTopDuringAnimation = false
    @ObservationIgnored private var anchor: ReadingPosition?
    // Only an explicit restoration may seek an offscreen row. Once aligned, a bookmark
    // can compensate for a layout change at rest, but must never reverse scrolling.
    @ObservationIgnored private var alignedOffset: CGFloat?
    @ObservationIgnored private var locating = false
    @ObservationIgnored private var lastOffset: CGFloat?
    /// The first post of a pulled list, while the scroll has to end before the list may go to its top.
    @ObservationIgnored private var pulledFrom: String?
    private(set) var revision = 0

    func position(at id: String) -> ReadingPosition? {
        guard let frame = frames[id], frame.maxY > inset, frame.minY < inset + height else { return nil }
        return ReadingPosition(anchorID: id, offset: inset - frame.minY)
    }

    var top: ReadingPosition? {
        let first = frames.filter { $0.value.maxY > inset }.min { $0.value.minY < $1.value.minY }
        return first.flatMap { position(at: $0.key) }
    }

    /// A reflow can make a row shorter than the saved offset or shrink the viewport.
    func correction(for saved: ReadingPosition) -> CGFloat? {
        guard let frame = frames[saved.anchorID], frame.height > 0, height > 0 else { return nil }
        let current = inset - frame.minY
        if abs(current - saved.offset) < 1 { return 0 }
        let margin = min(44, min(frame.height, height))
        let distance = min(max(saved.offset, margin - height), frame.height - margin)
        return distance - current
    }

    func appear(saved: ReadingPosition?, focus: String?, ids: [String]) {
        active = true
        alignedOffset = nil
        if !initialized {
            initialized = true
            anchor = saved ?? focus.map { ReadingPosition(anchorID: $0) }
        }
        contentChanged(ids: ids, focus: focus)
    }

    func contentChanged(ids: [String], focus: String?) {
        if let anchor, !ids.contains(anchor.anchorID) {
            alignedOffset = nil
            self.anchor = focus.flatMap { ids.contains($0) ? ReadingPosition(anchorID: $0) : nil }
        }
        locating = false
        lastOffset = nil
        invalidate()
    }

    var isAtTop: Bool { offset <= 1 }

    /// Whether the list goes to its top now that posts came in above `old`, its posts until now: a reader who was
    /// there, and not at a place to keep, stays there.
    func arrived(over old: [String], ids: [String]) -> Bool {
        guard isAtTop, anchor == nil, let first = old.first, let start = ids.firstIndex(of: first), start > 0 else {
            return false
        }
        return pulled(from: first, ids: ids)
    }

    /// Whether a list that began with `first` when it was pulled goes to its top now that it holds `ids`. A list that
    /// still scrolls decides at the end of it (``finishPull(ids:)``).
    func pulled(from first: String, ids: [String]) -> Bool {
        pulledFrom = first
        return interacting ? false : finishPull(ids: ids)
    }

    /// The posts that arrived push the first one down, which leaves the reader at the start of it. A reader who is
    /// further down scrolled there during the refresh, and stays.
    func finishPull(ids: [String]) -> Bool {
        guard let first = pulledFrom else { return false }
        pulledFrom = nil
        guard active else { return false }
        guard let top, let start = ids.firstIndex(of: first), let shown = ids.firstIndex(of: top.anchorID) else {
            return isAtTop
        }
        return shown < start || (shown == start && top.offset <= 1)
    }

    func disappear() {
        active = false
        pulledFrom = nil
        animatingFrom = nil
        reachedTopDuringAnimation = false
        interacting = false
        scrolled = false
    }

    func viewport(
        top: CGFloat, height: CGFloat, offset: CGFloat, contentHeight: CGFloat,
        onNativeTop: () -> Void = {}
    ) {
        let arrived = active && self.offset > 1 && offset <= 1 && self.height.isFinite
        let reflow = inset != top || self.height != height || self.contentHeight != contentHeight
        inset = top
        self.height = height
        self.offset = offset
        self.contentHeight = contentHeight
        // UIKit can move the viewport without a SwiftUI animation phase. A pending
        // restoration may itself pass through zero while the lazy stack measures.
        if arrived {
            if animatingFrom != nil {
                reachedTopDuringAnimation = true
            } else if !interacting, anchor == nil || alignedOffset != nil, lastOffset == nil {
                onNativeTop()
            }
        }
        if reflow { invalidate() }
    }

    func measure(_ id: String, frame: CGRect?) {
        let first = frames.isEmpty
        frames[id] = frame
        guard let anchor else { return }
        if let alignedOffset {
            guard id == anchor.anchorID, frame != nil, abs(offset - alignedOffset) < 1 else { return }
        }
        if id == anchor.anchorID || first { invalidate() }
    }

    private func invalidate() {
        guard active, !interacting, anchor != nil else { return }
        revision += 1
    }

    /// Wait for measurements, not a fixed delay. SwiftUI often keeps the correct row
    /// after a pop or insertion; in that case neither a seek nor an offset write is needed.
    func adjustment() -> Adjustment? {
        guard active, !interacting, let anchor, height.isFinite, height > 0, !frames.isEmpty else { return nil }
        guard let delta = correction(for: anchor) else {
            guard alignedOffset == nil, !locating, top != nil else { return nil }
            locating = true
            return .locate(anchor.anchorID)
        }
        locating = false
        guard abs(delta) >= 1 else {
            alignedOffset = offset
            lastOffset = nil
            return nil
        }
        if let alignedOffset, abs(offset - alignedOffset) >= 1 { return nil }
        let destination = min(max(0, offset + delta), max(0, contentHeight - height))
        guard destination.isFinite else { return nil }
        // At a boundary a short list cannot put the bookmarked row any closer.
        guard abs(destination - offset) >= 1 else {
            alignedOffset = offset
            lastOffset = nil
            return nil
        }
        if let lastOffset, abs(lastOffset - destination) < 1 { return nil }
        lastOffset = destination
        return .offset(destination)
    }

    func remember(_ place: ReadingPosition?) {
        anchor = place
        alignedOffset = place == nil ? nil : offset
        locating = false
        lastOffset = nil
        scrolled = false
    }

    /// A tab or status-bar scroll can be initiated by the system without a selection change.
    /// Reading-position corrections are performed without animation.
    func beginAnimation(from offset: CGFloat) {
        animatingFrom = offset
        reachedTopDuringAnimation = false
        interacting = true
    }

    func returnToTop() {
        remember(nil)
        animatingFrom = nil
        revision += 1
    }

    func beginInteraction(moved: Bool) {
        animatingFrom = nil
        interacting = true
        if moved && !scrolled {
            remember(nil)
            scrolled = true
        }
    }

    /// Tracking includes a simple tap. It must never replace the row just opened
    /// with the first visible row or turn a partially visible post into a scroll request.
    func endInteraction(
        firstID: String?, isThread: Bool, finalOffset: CGFloat? = nil, onTop: () -> Void = {},
        save: (ReadingPosition?) -> Void
    ) {
        interacting = false
        defer { animatingFrom = nil }
        guard active else { return }
        if !isThread, let start = animatingFrom, start > 1,
            reachedTopDuringAnimation || (finalOffset ?? offset) <= 1
        {
            returnToTop()
            save(nil)
            onTop()
            return
        }
        guard scrolled else {
            invalidate()
            return
        }
        scrolled = false
        guard let top else { return }
        let atTop = (finalOffset ?? offset) <= 1 || (top.anchorID == firstID && top.offset <= 0.5)
        remember(!isThread && atTop ? nil : top)
        save(anchor)
    }
}

extension View {
    func measuredPost(_ id: String, in geometry: PostListGeometry) -> some View {
        self.id(id)
            .onGeometryChange(for: CGRect.self) {
                $0.frame(in: .scrollView)
            } action: { frame in
                geometry.measure(id, frame: frame)
            }
            .onDisappear { geometry.measure(id, frame: nil) }
    }
}

extension EnvironmentValues {
    @Entry var tabReselection = 0
}

/// Changes when a pull to refresh ended and its posts are in the list, which began with `first` when it was pulled.
struct PulledList: Equatable {
    var count = 0
    var first = ""
}

enum TabListAnchor: Hashable {
    case start
}

private struct TabListScroll<ID: Hashable>: ViewModifier {
    @Environment(\.tabReselection) private var request
    let first: ID?

    func body(content: Content) -> some View {
        ScrollViewReader { proxy in
            content.onChange(of: request) {
                if let first { proxy.scrollTo(first, anchor: .top) }
            }
        }
    }
}

extension View {
    func scrollOnTabReselection<ID: Hashable>(to first: ID?) -> some View {
        modifier(TabListScroll(first: first))
    }
}

/// The live anchor belongs to this scroll view, even when another window reads
/// the same timeline. The persisted position seeds only a newly created list.
struct PostList<Rows: View>: View {
    let ids: [String]
    /// Read when the list appears, so that keeping the place while the reader scrolls makes nothing again.
    let saved: () -> ReadingPosition?
    var focus: String?
    var jump = 0
    var pulled = PulledList()
    var onTop: () -> Void = {}
    let save: (ReadingPosition?) -> Void
    @ViewBuilder let rows: (PostListGeometry, @escaping (String) -> Void) -> Rows

    @Environment(\.tabReselection) private var tabReselection
    @State private var geometry = PostListGeometry()
    @State private var position = ScrollPosition(idType: String.self)
    /// The compact rows that move aside for their actions (#246).
    @State private var swipes = SwipeRows()

    var body: some View {
        // The rows take the visible height from the layout. Written to state from the observed geometry, it would lay
        // the rows out again, change the height of the content and so the geometry, in one update.
        GeometryReader { visible in
            list.environment(\.visibleHeight, visible.size.height)
        }
    }

    private var list: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                rows(geometry, remember)
            }
            .scrollTargetLayout()
            .dismissesSwipedRow(of: swipes)
            .readableColumn()
        }
        .scrollPosition($position)
        .onScrollGeometryChange(for: Viewport.self) { scroll in
            Viewport(scroll)
        } action: { _, new in
            guard new.size.height > 0, new.size.width > 0 else { return }
            geometry.viewport(
                top: new.inset, height: new.size.height, offset: new.offset, contentHeight: new.contentHeight
            ) {
                if focus == nil { showTop() }
            }
        }
        .onScrollPhaseChange { _, phase, context in
            let offset = context.geometry.contentOffset.y + context.geometry.contentInsets.top
            switch phase {
            case .animating:
                geometry.beginAnimation(from: offset)
                swipes.scrolled()
            case .tracking: geometry.beginInteraction(moved: false)
            case .interacting, .decelerating:
                geometry.beginInteraction(moved: true)
                swipes.scrolled()
            case .idle:
                geometry.endInteraction(
                    firstID: ids.first, isThread: focus != nil, finalOffset: offset, onTop: pinToTop, save: save)
                if geometry.finishPull(ids: ids) { showTop() }
            @unknown default: break
            }
        }
        .onAppear { geometry.appear(saved: saved(), focus: focus, ids: ids) }
        .onDisappear {
            geometry.disappear()
            swipes.closeAll()
        }
        .onChange(of: ids) { old, ids in
            geometry.contentChanged(ids: ids, focus: focus)
            if focus == nil, geometry.arrived(over: old, ids: ids) { showTop() }
        }
        .onChange(of: jump) { showTop() }
        .onChange(of: pulled) {
            if geometry.pulled(from: pulled.first, ids: ids) { showTop() }
        }
        .onChange(of: tabReselection) {
            if focus == nil { showTop() }
        }
        .task(id: geometry.revision) {
            // Coalesce row and viewport measurements from the same layout pass.
            await Task.yield()
            guard !Task.isCancelled, let adjustment = geometry.adjustment() else { return }
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) {
                switch adjustment {
                case .locate(let id): position.scrollTo(id: id, anchor: .top)
                case .offset(let y): position.scrollTo(y: y)
                }
            }
        }
        .environment(\.swipeRows, swipes)
        .onGeometryChange(for: CGFloat.self) {
            $0.size.width
        } action: { width in
            swipes.listWidth = width
        }
    }

    private func showTop() {
        geometry.returnToTop()
        save(nil)
        pinToTop()
    }

    private func pinToTop() {
        var transaction = Transaction(animation: nil)
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            onTop()
            position.scrollTo(edge: .top)
        }
    }

    /// Keeps the place of the post that the reader opens. At its top the list has none to keep: it follows the newest.
    private func remember(_ id: String) {
        guard let place = geometry.position(at: id) else { return }
        if focus == nil && geometry.isAtTop {
            geometry.remember(nil)
            save(nil)
            return
        }
        geometry.remember(place)
        save(place)
    }
}

struct Viewport: Equatable {
    /// The size of the container, which leaves out its insets.
    let size: CGSize
    let inset: CGFloat
    let offset: CGFloat
    /// Infinite until the end is less than a viewport away. The height of a lazy stack is an estimate that changes
    /// several times in one update, and SwiftUI drops the third change it observes in one.
    let contentHeight: CGFloat

    init(size: CGSize, inset: CGFloat, offset: CGFloat, contentHeight: CGFloat) {
        self.size = size
        self.inset = inset
        self.offset = offset
        self.contentHeight = contentHeight - offset < 2 * size.height ? contentHeight : .infinity
    }

    init(_ scroll: ScrollGeometry) {
        self.init(
            size: scroll.containerSize, inset: scroll.contentInsets.top,
            offset: scroll.contentOffset.y + scroll.contentInsets.top, contentHeight: scroll.contentSize.height)
    }
}

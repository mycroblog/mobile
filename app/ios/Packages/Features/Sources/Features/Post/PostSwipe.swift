import SwiftUI
import UIKit

/// The rows of one list that move aside for their actions: one at a time has them out.
@Observable final class SwipeRows {
    /// The coordinate space of the rows of the list.
    static let space = "swipe-rows"

    /// The row whose actions are out, or coming out.
    private(set) var open: String?
    /// Where that row is among the rows, so that a tap on it is not one elsewhere.
    @ObservationIgnored var frame: CGRect?
    /// The row under a finger that moves it, which a scroll that begins beside it leaves alone.
    @ObservationIgnored var dragged: String?
    /// How wide the list is, to tell its leading edge where the reader reads from right to left.
    @ObservationIgnored var listWidth: CGFloat = 0
    @ObservationIgnored private var close: (() -> Void)?

    /// The row `id` starts to move or stays out, and the one that was out goes back.
    func reveal(_ id: String, close: @escaping () -> Void) {
        if open != id {
            self.close?()
            frame = nil
        }
        open = id
        self.close = close
    }

    /// The row `id` went back.
    func settled(_ id: String) {
        guard open == id else { return }
        open = nil
        close = nil
        frame = nil
    }

    /// Sends the row that is out back.
    func closeAll() {
        guard let close else { return }
        open = nil
        self.close = nil
        frame = nil
        close()
    }

    /// The list scrolls.
    func scrolled() {
        if dragged == nil { closeAll() }
    }

    /// A tap at `place` among the rows: one outside of the row that is out sends it back.
    func tapped(at place: CGPoint) {
        guard let frame, !frame.contains(place) else { return }
        closeAll()
    }
}

/// What the row around a compact post gives the post: where its menu and the share sheet come out, and the places a
/// finger may move sideways for something else.
final class PostRowHost {
    /// The coordinate space of the row.
    static let space = "post-row"

    let menu = ActionMenuOpener()
    /// The parts of the post that scroll sideways themselves, in the space of the row.
    var scrollers: [UUID: CGRect] = [:]
    var width: CGFloat = 0
}

extension EnvironmentValues {
    /// Whether the lists of posts leave out the row of actions of a post (#246).
    @Entry var compactPosts = false
    @Entry var swipeRows: SwipeRows?
    @Entry var postRowHost: PostRowHost?
}

/// The actions of the compact post in a row, which the row around it keeps behind its edges.
nonisolated struct PostCommandsKey: PreferenceKey {
    static var defaultValue: PostCommands? { nil }

    static func reduce(value: inout PostCommands?, nextValue: () -> PostCommands?) {
        value = value ?? nextValue()
    }
}

extension View {
    /// Lets the row of a compact post move aside for the actions of the post, and open its menu with a long press.
    /// `id` names the row in its list.
    @ViewBuilder func revealsPostActions(_ id: String, enabled: Bool) -> some View {
        if enabled { modifier(PostSwipe(id: id)) } else { self }
    }

    /// Keeps a finger that moves sideways here from moving the row of the post aside.
    func scrollsSidewaysInPost() -> some View { modifier(SidewaysScroller()) }

    /// Sends the row that is out back when the reader taps elsewhere among the rows.
    func dismissesSwipedRow(of rows: SwipeRows) -> some View { modifier(SwipeDismissal(rows: rows)) }
}

private struct SwipeDismissal: ViewModifier {
    let rows: SwipeRows

    func body(content: Content) -> some View {
        content
            .coordinateSpace(.named(SwipeRows.space))
            .simultaneousGesture(
                SpatialTapGesture(coordinateSpace: .named(SwipeRows.space)).onEnded { rows.tapped(at: $0.location) },
                isEnabled: rows.open != nil)
    }
}

private struct SidewaysScroller: ViewModifier {
    @Environment(\.postRowHost) private var host
    @State private var id = UUID()

    func body(content: Content) -> some View {
        content
            .onGeometryChange(for: CGRect.self) {
                $0.frame(in: .named(PostRowHost.space))
            } action: { frame in
                host?.scrollers[id] = frame
            }
            .onDisappear { host?.scrollers[id] = nil }
    }
}

/// The row moves along the screen, whatever the reading direction: inside, left is left. The post and the actions
/// read in the direction of the reader.
private struct PostSwipe: ViewModifier {
    let id: String

    @Environment(\.layoutDirection) private var direction
    @Environment(\.reduceAppMotion) private var reduceMotion
    @Environment(\.swipeRows) private var rows
    /// How wide one action is. Four of them leave some of the post in sight.
    @ScaledMetric(relativeTo: .body) private var actionWidth: CGFloat = 68
    @State private var host = PostRowHost()
    @State private var commands: PostCommands?
    @State private var track = SwipeTrack()
    /// How far the finger that is on the row moved it, toward the trailing edge.
    @State private var drag: CGFloat?
    /// The side whose actions are made: the one that shows, and until the row is back the one that showed.
    @State private var made: SwipeTrack.Side?

    private var rightToLeft: Bool { direction == .rightToLeft }
    private var position: CGFloat { drag.map { track.position(dragged: $0) } ?? track.rest }
    private var buttonWidth: CGFloat { min(actionWidth, max(44, host.width * 0.8 / 4)) }
    private var settle: Animation { reduceMotion ? .easeOut(duration: 0.15) : .snappy(duration: 0.25) }
    /// Whether a tap on the post sends a row back and does nothing else: this row is out, or another one is.
    private var covered: Bool { position != 0 || (rows?.open).map { $0 != id } == true }

    func body(content: Content) -> some View {
        let position = position
        let side = SwipeTrack.side(at: position) ?? made
        content
            .environment(\.postRowHost, host)
            .overlay {
                if covered {
                    Color.clear.contentShape(Rectangle())
                        .onTapGesture(perform: dismiss)
                        .accessibilityHidden(true)
                }
            }
            .environment(\.layoutDirection, direction)
            .offset(x: rightToLeft ? -position : position)
            .background(alignment: (side == .leading) == rightToLeft ? .trailing : .leading) {
                if let side, let commands {
                    PostSwipeStrip(
                        commands: commands, side: side, buttonWidth: buttonWidth, share: { host.menu.share($0) },
                        done: dismiss
                    )
                    .equatable()
                    .environment(\.layoutDirection, direction)
                    .frame(width: buttonWidth * 4)
                    .frame(
                        width: abs(position), alignment: (side == .leading) == rightToLeft ? .trailing : .leading
                    )
                    .background(.fill.tertiary)
                    .clipped()
                    // On its way back the row covers them again: nothing of them is left to tap or to read.
                    .allowsHitTesting(position != 0)
                    .accessibilityHidden(position == 0)
                }
            }
            .background {
                if let commands { PostRowMenu(commands: commands, opener: host.menu).equatable() }
            }
            .background {
                if position != 0 {
                    Color.clear.onGeometryChange(for: CGRect.self) {
                        $0.frame(in: .named(SwipeRows.space))
                    } action: { frame in
                        if rows?.open == id { rows?.frame = frame }
                    }
                }
            }
            .coordinateSpace(.named(PostRowHost.space))
            .onGeometryChange(for: CGFloat.self) {
                $0.size.width
            } action: { width in
                host.width = width
                close()
            }
            .onPreferenceChange(PostCommandsKey.self) { commands = $0 }
            .gesture(
                RowPan(
                    enabled: commands != nil, rightToLeft: rightToLeft, host: host, rows: rows, began: began,
                    changed: changed, ended: ended)
            )
            .gesture(MenuPress(enabled: commands != nil) { host.menu.open(at: $0) })
            .environment(\.layoutDirection, .leftToRight)
            .onChange(of: commands == nil) { _, none in if none { close() } }
            .onDisappear {
                if rows?.dragged == id { rows?.dragged = nil }
                rows?.settled(id)
            }
    }

    /// A distance along the screen as one toward the trailing edge.
    private func toTrailing(_ distance: CGFloat) -> CGFloat { rightToLeft ? -distance : distance }

    private func began() {
        let width = commands == nil ? 0 : buttonWidth * 4
        track.leading = width
        track.trailing = width
        rows?.dragged = id
        rows?.reveal(id, close: close)
        drag = 0
    }

    private func changed(_ translation: CGFloat) {
        let moved = toTrailing(translation)
        drag = moved
        if let side = SwipeTrack.side(at: track.position(dragged: moved)), made != side { made = side }
    }

    private func ended(_ translation: CGFloat, _ velocity: CGFloat) {
        let side = track.settled(dragged: toTrailing(translation), velocity: toTrailing(velocity))
        if rows?.dragged == id { rows?.dragged = nil }
        rest(at: side)
        if side == nil { rows?.settled(id) }
    }

    /// Sends the row back.
    private func close() {
        guard track.open != nil || drag != nil else { return }
        rest(at: nil)
        rows?.settled(id)
    }

    /// Lets the row come to rest with the actions of `side` out, or with none. The actions that showed stay until it
    /// is there.
    private func rest(at side: SwipeTrack.Side?) {
        if let side { made = side }
        withAnimation(settle) {
            track.open = side
            drag = nil
        } completion: {
            if track.open == nil, drag == nil { made = nil }
        }
    }

    /// Sends back the row of the list that is out, which may be another one.
    private func dismiss() {
        if let rows { rows.closeAll() }
        close()
    }
}

/// The menu of the post behind its row, which a long press and VoiceOver open. It shows nothing.
private struct PostRowMenu: View, Equatable {
    let commands: PostCommands
    let opener: ActionMenuOpener

    var body: some View {
        ActionMenu(
            label: String(localized: "More Actions"), opener: opener, groups: commands.menu, choose: commands.choose
        )
        .disabled(commands.updating)
        .accessibilityHidden(true)
    }

    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.commands == other.commands && one.opener === other.opener
    }
}

/// The actions behind one edge of a row. It is made only while the row uncovers it. Its closures do the same each
/// time the row is made.
private struct PostSwipeStrip: View, Equatable {
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.commands == other.commands && one.side == other.side && one.buttonWidth == other.buttonWidth
    }

    let commands: PostCommands
    let side: SwipeTrack.Side
    let buttonWidth: CGFloat
    let share: (URL) -> Void
    /// Sends the row back.
    let done: () -> Void

    var body: some View {
        let actions = side == .leading ? commands.leadingActions : commands.trailingActions
        GeometryReader { proxy in
            // A post can be taller than the screen: the actions stay in the middle of what shows of it.
            let shown = proxy.bounds(of: .scrollView) ?? CGRect(origin: .zero, size: proxy.size)
            let top = max(0, shown.minY)
            let bottom = min(proxy.size.height, shown.maxY)
            let middle = bottom > top ? (top + bottom) / 2 : proxy.size.height / 2
            HStack(spacing: 0) {
                ForEach(actions) { action in
                    button(action, middle: middle, height: proxy.size.height)
                }
            }
        }
    }

    @ViewBuilder private func button(_ action: PostSwipeAction, middle: CGFloat, height: CGFloat) -> some View {
        let post = commands.post.id
        if action.kind == .more {
            ActionMenu(
                label: action.title, symbol: action.symbol, textStyle: .title3,
                identifier: "swipe-more-\(post)", groups: commands.menu
            ) { choice in
                commands.choose(choice)
                done()
            }
            .disabled(!action.available)
            .frame(width: buttonWidth, height: min(height, buttonWidth))
            .position(x: buttonWidth / 2, y: middle)
            .frame(width: buttonWidth, height: height)
        } else {
            Button {
                if action.kind == .share {
                    if let link = commands.shareLink { share(link) }
                } else {
                    commands.perform(action.kind)
                }
                done()
            } label: {
                Image(systemName: action.symbol)
                    .font(.title3)
                    .foregroundStyle(action.active ? Color.accentColor : Color.secondary)
                    .opacity(action.allowed ? 1 : 0.4)
                    .position(x: buttonWidth / 2, y: middle)
                    .frame(width: buttonWidth, height: height)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(!action.available)
            .accessibilityLabel(Text(verbatim: action.title))
            .accessibilityAddTraits(action.active ? .isSelected : [])
            .accessibilityIdentifier("swipe-\(action.kind.rawValue)-\(post)")
        }
    }
}

/// A finger that moves a row sideways. It begins only along the row, so a finger that moves up or down scrolls the
/// list, and it leaves to the system what begins at the leading edge of the list, where the way back is.
private struct RowPan: UIGestureRecognizerRepresentable {
    let enabled: Bool
    let rightToLeft: Bool
    let host: PostRowHost
    let rows: SwipeRows?
    let began: () -> Void
    /// How far the finger went along the screen.
    let changed: (CGFloat) -> Void
    /// How far the finger went along the screen, and how fast it left.
    let ended: (CGFloat, CGFloat) -> Void

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        /// How close to the leading edge of the list a finger belongs to the system.
        static let edge: CGFloat = 20

        let converter: CoordinateSpaceConverter
        var rightToLeft = false
        var host: PostRowHost?
        var rows: SwipeRows?

        init(converter: CoordinateSpaceConverter) { self.converter = converter }

        func gestureRecognizerShouldBegin(_ recognizer: UIGestureRecognizer) -> Bool {
            guard let pan = recognizer as? UIPanGestureRecognizer else { return false }
            let velocity = pan.velocity(in: nil)
            guard abs(velocity.x) > abs(velocity.y) else { return false }
            let moved = converter.localTranslation ?? .zero
            let now = converter.location(in: .named(PostRowHost.space))
            let start = CGPoint(x: now.x - moved.x, y: now.y - moved.y)
            if host?.scrollers.values.contains(where: { $0.contains(start) }) == true { return false }
            let fromLeft = converter.location(in: .scrollView).x - moved.x
            if !rightToLeft { return fromLeft >= Self.edge }
            guard let listWidth = rows?.listWidth, listWidth > 0 else { return true }
            return listWidth - fromLeft >= Self.edge
        }

        /// A swipe back that begins anywhere in the content waits for this one, which a row takes first.
        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer
        ) -> Bool {
            guard let navigation = navigation(of: other) else { return false }
            return other === navigation.interactiveContentPopGestureRecognizer
        }

        /// The swipe back from the edge of the screen comes first.
        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer, shouldRequireFailureOf other: UIGestureRecognizer
        ) -> Bool {
            guard let navigation = navigation(of: other) else { return false }
            return other === navigation.interactivePopGestureRecognizer
        }

        private func navigation(of recognizer: UIGestureRecognizer) -> UINavigationController? {
            var responder: UIResponder? = recognizer.view
            while let current = responder {
                if let navigation = current as? UINavigationController { return navigation }
                responder = current.next
            }
            return nil
        }
    }

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator { Coordinator(converter: converter) }

    func makeUIGestureRecognizer(context: Context) -> UIPanGestureRecognizer {
        let recognizer = UIPanGestureRecognizer()
        recognizer.maximumNumberOfTouches = 1
        recognizer.delegate = context.coordinator
        update(recognizer, context.coordinator)
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: UIPanGestureRecognizer, context: Context) {
        update(recognizer, context.coordinator)
    }

    private func update(_ recognizer: UIPanGestureRecognizer, _ coordinator: Coordinator) {
        coordinator.rightToLeft = rightToLeft
        coordinator.host = host
        coordinator.rows = rows
        if recognizer.isEnabled != enabled { recognizer.isEnabled = enabled }
    }

    func handleUIGestureRecognizerAction(_ recognizer: UIPanGestureRecognizer, context: Context) {
        let moved = context.converter.localTranslation?.x ?? recognizer.translation(in: nil).x
        switch recognizer.state {
        case .began:
            // The row starts from where it is, not from the distance that told a swipe from a tap.
            recognizer.setTranslation(.zero, in: nil)
            began()
            changed(0)
        case .changed: changed(moved)
        case .ended: ended(moved, context.converter.localVelocity?.x ?? recognizer.velocity(in: nil).x)
        case .cancelled, .failed: ended(moved, 0)
        default: break
        }
    }
}

/// A finger that rests on a row opens the menu of its post where it rests.
private struct MenuPress: UIGestureRecognizerRepresentable {
    let enabled: Bool
    let open: (CGPoint) -> Void

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.isEnabled = enabled
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        if recognizer.isEnabled != enabled { recognizer.isEnabled = enabled }
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        if recognizer.state == .began { open(context.converter.location(in: .named(PostRowHost.space))) }
    }
}

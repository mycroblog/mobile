import CoreGraphics

/// Where a row that moves aside rests and how far a finger takes it, along the reading direction: a positive distance
/// is toward the trailing edge, which uncovers what is behind the leading one.
nonisolated struct SwipeTrack: Equatable, Sendable {
    enum Side: Sendable {
        case leading
        case trailing
    }

    /// How wide the actions behind the leading edge are, or 0 without any.
    var leading: CGFloat = 0
    /// How wide the actions behind the trailing edge are, or 0 without any.
    var trailing: CGFloat = 0
    /// The side whose actions are out.
    var open: Side?

    /// How fast a finger leaves, in points a second, for its direction to count more than how far it went.
    static let flick: CGFloat = 300
    /// The part of the way past the end that the row still follows the finger.
    static let resistance: CGFloat = 0.2

    /// Where the row is with no finger on it.
    var rest: CGFloat {
        switch open {
        case .leading: leading
        case .trailing: -trailing
        case nil: 0
        }
    }

    /// Where the row is when a finger moved it by `translation` from its rest. Past the actions it only gives a
    /// little, so a long swipe uncovers nothing more.
    func position(dragged translation: CGFloat) -> CGFloat {
        let wanted = rest + translation
        if wanted > leading { return leading + (wanted - leading) * Self.resistance }
        if wanted < -trailing { return -trailing + (wanted + trailing) * Self.resistance }
        return wanted
    }

    /// The side that stays out when the finger leaves after `translation` at `velocity`: a flick decides by its
    /// direction, a slow finger by the half of the actions.
    func settled(dragged translation: CGFloat, velocity: CGFloat) -> Side? {
        let position = position(dragged: translation)
        if velocity > Self.flick { return position > 0 && leading > 0 ? .leading : nil }
        if velocity < -Self.flick { return position < 0 && trailing > 0 ? .trailing : nil }
        if leading > 0, position > leading / 2 { return .leading }
        if trailing > 0, position < -trailing / 2 { return .trailing }
        return nil
    }

    /// The side that shows at `position`.
    static func side(at position: CGFloat) -> Side? {
        position > 0 ? .leading : position < 0 ? .trailing : nil
    }
}

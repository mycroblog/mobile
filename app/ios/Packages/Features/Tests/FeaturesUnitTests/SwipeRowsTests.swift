import CoreGraphics
import Testing

@testable import Features

/// The rows of one list that move aside for their actions (#246): one at a time has them out, and it goes back when
/// the reader taps elsewhere, scrolls the list or moves another row.
@MainActor
struct SwipeRowsTests {
    private let rows = SwipeRows()

    /// How often each row was sent back.
    private final class Sent {
        var back: [String: Int] = [:]
    }

    private let sent = Sent()

    private func reveal(_ id: String) {
        let sent = sent
        rows.reveal(id) { sent.back[id, default: 0] += 1 }
    }

    @Test func noRowIsOutAtFirst() {
        #expect(rows.open == nil)
        rows.closeAll()
        rows.scrolled()
        rows.tapped(at: .zero)
        #expect(rows.open == nil)
    }

    @Test func theRowThatMovesIsTheOneThatIsOutUntilItWentBack() {
        reveal("a")
        #expect(rows.open == "a")
        // It stays out, or moves again: nothing sends it back.
        reveal("a")
        #expect(rows.open == "a")
        #expect(sent.back.isEmpty)
        rows.settled("a")
        #expect(rows.open == nil)
        #expect(sent.back.isEmpty)
    }

    @Test func revealingAnotherRowSendsTheFirstBack() {
        reveal("a")
        reveal("b")
        #expect(sent.back == ["a": 1])
        #expect(rows.open == "b")
        // The first one arriving does not take the second for it.
        rows.settled("a")
        #expect(rows.open == "b")
        reveal("a")
        #expect(sent.back == ["a": 1, "b": 1])
        #expect(rows.open == "a")
    }

    @Test func scrollingTheListSendsTheRowBack() {
        reveal("a")
        rows.scrolled()
        #expect(sent.back == ["a": 1])
        rows.settled("a")
        #expect(rows.open == nil)
    }

    /// A finger that moves a row sideways never moves exactly along it.
    @Test func theRowUnderAFingerStaysWhileTheListMovesALittle() {
        reveal("a")
        rows.dragged = "a"
        rows.scrolled()
        #expect(sent.back.isEmpty)
        #expect(rows.open == "a")
        rows.dragged = nil
        rows.scrolled()
        #expect(sent.back == ["a": 1])
    }

    @Test func aTapElsewhereSendsTheRowBackAndOneOnItDoesNot() {
        reveal("a")
        rows.frame = CGRect(x: 0, y: 100, width: 390, height: 120)
        rows.tapped(at: CGPoint(x: 200, y: 160))
        #expect(sent.back.isEmpty)
        #expect(rows.open == "a")
        // On the row above, on the one below, and on what is not a post.
        for place in [CGPoint(x: 200, y: 40), CGPoint(x: 200, y: 400), CGPoint(x: 200, y: 2000)] {
            reveal("a")
            rows.frame = CGRect(x: 0, y: 100, width: 390, height: 120)
            let before = sent.back["a", default: 0]
            rows.tapped(at: place)
            #expect(sent.back["a", default: 0] == before + 1, "\(place)")
            rows.settled("a")
            #expect(rows.open == nil)
        }
    }

    @Test func closingEveryRowSendsTheOneThatIsOutBack() {
        reveal("a")
        rows.closeAll()
        #expect(sent.back == ["a": 1])
        rows.settled("a")
        #expect(rows.open == nil)
        // Nothing is out any more.
        rows.closeAll()
        rows.scrolled()
        #expect(sent.back == ["a": 1])
    }
}

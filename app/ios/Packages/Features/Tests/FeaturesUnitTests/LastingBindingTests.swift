import SwiftUI
import Testing

@testable import Features

@MainActor struct LastingBindingTests {
    nonisolated struct Row: Identifiable, Equatable, Sendable {
        let id: String
        var text = ""
    }

    @MainActor final class Box {
        var rows = [Row(id: "a"), Row(id: "b")]
        var choice: String? = "x"
    }

    private let box = Box()
    private var rows: Binding<[Row]> { Binding(get: { box.rows }, set: { box.rows = $0 }) }
    private var choice: Binding<String?> { Binding(get: { box.choice }, set: { box.choice = $0 }) }

    @Test func anElementIsFoundWhereverItIs() {
        let second = rows.lasting(box.rows[1])
        box.rows.remove(at: 0)
        second.wrappedValue.text = "written"
        #expect(box.rows == [Row(id: "b", text: "written")])
    }

    @Test func aRemovedElementReadsAsItWasAndIgnoresWrites() {
        let first = rows.lasting(box.rows[0])
        let last = rows.lasting(at: 1, box.rows[1])
        box.rows = []
        first.wrappedValue.text = "late"
        last.wrappedValue.text = "late"
        #expect(first.wrappedValue == Row(id: "a"))
        #expect(last.wrappedValue == Row(id: "b"))
        #expect(box.rows.isEmpty)
    }

    @Test func aValueTurnedOffStaysOff() throws {
        let value = try #require(Binding(lasting: choice))
        value.wrappedValue = "y"
        #expect(box.choice == "y")
        box.choice = nil
        value.wrappedValue = "late"
        #expect(value.wrappedValue == "x")
        #expect(box.choice == nil)
        #expect(Binding(lasting: choice) == nil)
    }
}

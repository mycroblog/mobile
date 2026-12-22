import SwiftUI

/// Bindings to what may go away while its fields are on screen, as when a row is removed with the keyboard in it.
/// SwiftUI may read them once more on the way out: they then read as they last were, and ignore what is written.
extension Binding where Value: Sendable {
    /// The value of `optional`, or nil when there is none now.
    init?(lasting optional: Binding<Value?>) {
        guard let last = optional.wrappedValue else { return nil }
        self.init(
            get: { optional.wrappedValue ?? last },
            set: { if optional.wrappedValue != nil { optional.wrappedValue = $0 } })
    }

    /// The element with the ID of `last`, wherever it is now.
    func lasting<Element: Identifiable & Sendable>(_ last: Element) -> Binding<Element>
    where Value == [Element], Element.ID: Sendable {
        let id = last.id
        return Binding<Element>(
            get: { wrappedValue.first { $0.id == id } ?? last },
            set: { value in
                guard let index = wrappedValue.firstIndex(where: { $0.id == id }) else { return }
                wrappedValue[index] = value
            })
    }

    /// The element at `index`, now `last`.
    func lasting<Element: Sendable>(at index: Int, _ last: Element) -> Binding<Element> where Value == [Element] {
        Binding<Element>(
            get: { wrappedValue.indices.contains(index) ? wrappedValue[index] : last },
            set: { if wrappedValue.indices.contains(index) { wrappedValue[index] = $0 } })
    }
}

import Domain
import EventKit
import EventKitUI
import SwiftUI

/// The system's editor of a new calendar event, filled in with `event`. The system runs it apart from the app, so it
/// needs no access to the calendar.
struct EventCalendarEditor: UIViewControllerRepresentable {
    let event: EventInfo
    let link: URL
    let close: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(close: close) }

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore()
        let entry = EKEvent(eventStore: store)
        entry.title = event.settings.title
        entry.startDate = event.dates.start
        entry.endDate = event.dates.end
        entry.timeZone = TimeZone(identifier: event.settings.zone)
        entry.notes = event.settings.details
        entry.url = link
        if let place = event.settings.places.first(where: { $0.kind == .physical }) {
            entry.location = [place.name, place.address].filter { !$0.isEmpty }.joined(separator: ", ")
        }
        let controller = EKEventEditViewController()
        controller.eventStore = store
        controller.event = entry
        controller.editViewDelegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: EKEventEditViewController, context: Context) {}

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        private let close: () -> Void
        init(close: @escaping () -> Void) { self.close = close }

        func eventEditViewController(
            _ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction
        ) { close() }
    }
}

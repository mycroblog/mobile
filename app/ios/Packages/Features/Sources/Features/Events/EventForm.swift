import Domain
import Foundation

/// What the event editor holds: a new event, or the changes to `base` as the server had it when the editor opened.
struct EventForm: Equatable {
    /// A date in the list, which keeps its identity while the ones before it are removed.
    nonisolated struct DateRow: Identifiable, Equatable {
        let id = UUID()
        var dates: EventTime
    }

    let base: EventInfo?
    var draft: EventDraft
    var dates: [DateRow]
    var polling = false
    var changingDate = false

    init(event: EventInfo? = nil, now: Date = .now) {
        base = event
        let proposed = EventTime(start: now.addingTimeInterval(86400))
        dates = [DateRow(dates: event?.dates ?? proposed)]
        draft = event?.settings ?? EventDraft(schedule: .fixed(proposed))
    }

    var submission: EventDraft {
        var result = draft
        if base != nil && !changingDate {
            result.schedule = .unchanged
        } else if polling {
            result.schedule = .poll(dates.map(\.dates))
        } else if let first = dates.first {
            result.schedule = .fixed(first.dates)
        }
        return result
    }

    var isValid: Bool { submission.isValid(editing: base != nil) }

    var mutation: EventMutation? {
        base.map { .edit(submission, base: $0.settings, organizer: $0.organizerAccess) }
    }

    mutating func addDate() {
        dates.append(DateRow(dates: EventTime(start: (dates.last?.dates.start ?? .now).addingTimeInterval(86400))))
    }
}

import Domain
import Foundation
import GeneratedAPI
import OpenAPIRuntime

extension APIClient: EventService {
    public func events(organizer: String?, ended: Bool, cursor: String?) async throws -> ItemsPage<EventInfo> {
        let query = Operations.ListEvents.Input.Query(
            organizerId: organizer, ended: ended ? true : nil, cursor: cursor)
        switch try await generated.listEvents(query: query) {
        case .ok(let response):
            let page = try response.body.json
            var items = page.value2.items
            var cursor = page.value1.nextCursor
            if ended {
                // A server before 0.4.1 does not know the ended ones and answers with the others. The clock of this
                // device may be some minutes behind the server's.
                items.removeAll { $0.endsAt > .now + 300 }
                if items.count < page.value2.items.count { cursor = nil }
            }
            // An event with a value that this version does not know is left out, not the page.
            return ItemsPage(items.compactMap { try? EventInfo($0) }, cursor: cursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func event(_ id: String) async throws -> EventInfo {
        switch try await generated.getEvent(path: .init(id: id)) {
        case .ok(let response): return try EventInfo(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func createEvent(_ draft: EventDraft, key: String) async throws -> EventInfo {
        guard draft.isValid(editing: false) else { throw TimelineLoadError.invalidAnswer }
        let request = try Components.Schemas.EventCreate(draft)
        switch try await generated.createEvent(headers: .init(idempotencyKey: key), body: .json(request)) {
        case .created(let response): return try EventInfo(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func calendarFile(_ id: String) async throws -> Data {
        switch try await generated.getEventCalendar(path: .init(id: id)) {
        case .ok(let response): return try await Data(collecting: response.body.textCalendar, upTo: 2_000_000)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func changeEvent(_ id: String, _ action: EventMutation, key: String) async throws -> EventInfo? {
        switch action {
        case .edit(let draft, let base, let organizer):
            guard draft.isValid(editing: true) else { throw TimelineLoadError.invalidAnswer }
            let request = try Components.Schemas.EventUpdate(draft, base: base, organizer: organizer)
            switch try await generated.updateEvent(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .cancel(let note):
            switch try await generated.cancelEvent(
                path: .init(id: id), headers: .init(idempotencyKey: key),
                body: .json(.init(note: note.isEmpty ? nil : note)))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .answer(let value):
            guard let answer = Components.Schemas.EventAnswer(rawValue: value.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            switch try await generated.answerEvent(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(answer: answer)))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .coorganizer(let person, true):
            switch try await generated.assignEventCoorganizer(
                path: .init(id: id, accountId: person), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .coorganizer(let person, false):
            switch try await generated.removeEventCoorganizer(
                path: .init(id: id, accountId: person), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .approval(let person, true):
            switch try await generated.approveEventAttendee(
                path: .init(id: id, accountId: person), headers: .init(idempotencyKey: key))
            {
            case .ok: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .approval(let person, false):
            switch try await generated.revokeEventAttendeeApproval(
                path: .init(id: id, accountId: person), headers: .init(idempotencyKey: key))
            {
            case .ok: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .invite(let person):
            switch try await generated.inviteToEvent(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(accountId: person)))
            {
            case .created: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .revoke(let person):
            switch try await generated.revokeEventInvitation(
                path: .init(id: id, accountId: person), headers: .init(idempotencyKey: key))
            {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .add(let date):
            switch try await generated.addEventCandidate(
                path: .init(id: id), headers: .init(idempotencyKey: key),
                body: .json(.init(startsAt: date.start, endsAt: date.end)))
            {
            case .created: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .withdraw(let candidate):
            switch try await generated.withdrawEventCandidate(
                path: .init(id: id, candidateId: candidate), headers: .init(idempotencyKey: key))
            {
            case .noContent: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .vote(let candidate, let value):
            guard let vote = Components.Schemas.EventVote(rawValue: value.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            switch try await generated.voteEventCandidate(
                path: .init(id: id, candidateId: candidate), headers: .init(idempotencyKey: key),
                body: .json(.init(vote: vote)))
            {
            case .ok: return nil
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .confirm(let candidate):
            switch try await generated.confirmEventCandidate(
                path: .init(id: id, candidateId: candidate), headers: .init(idempotencyKey: key))
            {
            case .ok(let response): return try EventInfo(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func eventPeople(_ id: String, list: EventPeople, cursor: String?) async throws -> ItemsPage<EventPerson> {
        switch list {
        case .attendees:
            switch try await generated.listEventAttendees(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map {
                        EventPerson(
                            Account($0.account), answer: EventAnswer(rawValue: $0.answer.rawValue),
                            approved: $0.approved, organizes: $0.organizes)
                    }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .invitations:
            switch try await generated.listEventInvitations(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map {
                        EventPerson(Account($0.account), invitedAt: $0.invitedAt)
                    }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .ballots(let candidate, let filter):
            let vote = filter.flatMap { Components.Schemas.EventVote(rawValue: $0.rawValue) }
            switch try await generated.listEventCandidateVotes(
                path: .init(id: id, candidateId: candidate), query: .init(vote: vote, cursor: cursor))
            {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map {
                        EventPerson(Account($0.account), vote: EventVote(rawValue: $0.vote.rawValue))
                    }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func candidates(_ id: String) async throws -> [EventCandidate] {
        switch try await generated.listEventCandidates(path: .init(id: id)) {
        case .ok(let response):
            return try response.body.json.items.map { candidate in
                EventCandidate(
                    id: candidate.id, dates: .init(start: candidate.startsAt, end: candidate.endsAt),
                    yes: candidate.yesCount, maybe: candidate.maybeCount, no: candidate.noCount,
                    vote: candidate.vote.flatMap { EventVote(rawValue: $0.value1.rawValue) },
                    confirmed: candidate.confirmed)
            }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func searchInvitees(_ text: String) async throws -> [Account] {
        try await page(.accounts(text)).entries.compactMap { entry in
            guard case .account(let value) = entry else { return nil }
            return value
        }
    }

    public func reminders(_ value: EventReminders?) async throws -> EventReminders {
        let result: Components.Schemas.EventReminders
        if let value {
            guard value.isValid else { throw TimelineLoadError.invalidAnswer }
            let request = Components.Schemas.EventRemindersUpdate(
                minutesBefore: value.defaults ? nil : value.minutes, defaults: value.defaults)
            switch try await generated.updateEventReminders(
                headers: .init(idempotencyKey: UUID().uuidString), body: .json(request))
            {
            case .ok(let response): result = try response.body.json
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        } else {
            switch try await generated.getEventReminders() {
            case .ok(let response): result = try response.body.json
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        return EventReminders(minutes: result.minutesBefore, defaults: result.defaults)
    }

    public func board(_ id: String, cursor: String?) async throws -> PostPage {
        switch try await generated.listEventBoard(path: .init(id: id), query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            let items = page.value2.items
            guard items.allSatisfy({ $0.eventBoard?.value1.eventId == id }) else {
                throw TimelineLoadError.invalidAnswer
            }
            return PostPage(
                posts: items.map { Post($0) }, accounts: items.map { Account($0.account) },
                entryIDs: items.map(\.id), nextCursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func postToBoard(_ id: String, draft: PostDraft, mediaIDs: [String], key: String) async throws -> PostPage {
        guard draft.eventID == id, draft.media.count == mediaIDs.count, draft.poll?.isValid != false else {
            throw TimelineLoadError.invalidAnswer
        }
        try await applyFocus(draft, ids: mediaIDs, key: key)
        let media = draft.attachments(mediaIDs)
        let poll = draft.poll.map {
            Components.Schemas.PollInput(
                options: $0.options, expiresIn: $0.expiresIn, multiple: $0.multiple, hideTotals: $0.hideTotals)
        }
        let request = Components.Schemas.EventBoardPostCreate(
            text: draft.text, spoilerText: draft.spoilerText,
            sensitive: draft.sensitive, language: draft.language.isEmpty ? nil : draft.language,
            inReplyToId: draft.replyTo.map { .init(value1: $0) },
            media: media.isEmpty ? nil : media, poll: poll)
        do {
            switch try await generated.postToEventBoard(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
            {
            case .created(let response): return PostPage(status: try response.body.json)
            case .unprocessableContent(let response):
                throw Self.rejection(try response.body.applicationProblemJson)
            case .default(let status, let problem):
                if status == 409, let delay = problem.headers.retryAfter {
                    throw TimelineLoadError.rateLimited(retryAfter: delay)
                }
                throw Self.timelineError(status: status, problem)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch let error as PostRejection {
            throw error
        } catch { throw try Self.timelineError(error) }
    }
}

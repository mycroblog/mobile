import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func moderation(cursor: String?) async throws -> ItemsPage<ModerationDecision> {
        switch try await generated.listOwnModerationActions(query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(page.value2.items.map(ModerationDecision.init), cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func appealAction(_ id: String, text: String, key: String) async throws -> ModerationDecision {
        switch try await generated.appealModerationAction(
            path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(text: text)))
        {
        case .ok(let response): return ModerationDecision(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func hookAppeal(_ id: String) async throws -> AppealResult {
        switch try await generated.getOwnHookAppeal(path: .init(id: id)) {
        case .ok(let response): return AppealResult(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func appealRefusal(_ id: String, post: String, comment: String, key: String) async throws -> AppealResult {
        switch try await generated.appealHookDecision(
            path: .init(id: id), headers: .init(idempotencyKey: key),
            body: .json(.init(statusText: post, comment: comment.isEmpty ? nil : comment)))
        {
        case .ok(let response): return AppealResult(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

extension ModerationDecision {
    fileprivate init(_ action: Components.Schemas.ModerationAction) {
        let reason = [action.reasonCategoryLabel, action.publicReason].compactMap { $0 }.joined(separator: "\n")
        self.init(
            id: action.id, kind: action.kindLabel, reason: reason, state: action.state.rawValue,
            issued: action.issuedAt, expires: action.expiresAt, lifted: action.liftedAt, posts: action.statusIds,
            appealable: action.appealable, deadline: action.appealDeadline,
            appeal: action.appeal.map {
                AppealResult(
                    state: $0.state.rawValue, submitted: $0.submittedAt, decided: $0.decidedAt,
                    reason: $0.decisionReason, text: $0.text)
            })
    }
}

extension AppealResult {
    fileprivate init(_ appeal: Components.Schemas.OwnHookAppeal) {
        self.init(state: appeal.state.rawValue, submitted: appeal.submittedAt, decided: appeal.decidedAt)
    }
}

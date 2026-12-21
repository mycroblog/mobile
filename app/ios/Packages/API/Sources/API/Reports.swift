import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func reportRules() async throws -> [ReportRule] {
        switch try await generated.getInstance() {
        case .ok(let response):
            return try response.body.json.rules.map { ReportRule(id: $0.id, text: $0.text, hint: $0.hint) }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func reportPosts(account: String, cursor: String?) async throws -> PostPage {
        switch try await generated.listAccountStatuses(
            path: .init(id: account), query: .init(excludeBoosts: true, cursor: cursor))
        {
        case .ok(let response): return PostPage(try response.body.json.value1)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func report(_ report: ReportDraft, key: String) async throws {
        guard report.valid, let category = Components.Schemas.ReportCategory(rawValue: report.reason.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        let comment = report.comment.trimmingCharacters(in: .whitespacesAndNewlines)
        var request = Components.Schemas.CreateReportRequest(
            accountId: .init(value1: report.target.accountID),
            statusIds: report.posts.isEmpty ? nil : report.posts.sorted(), category: category,
            ruleIds: report.rules.isEmpty ? nil : report.rules.sorted(),
            comment: comment.isEmpty ? nil : comment, forward: report.forward)
        switch report.target {
        case .person: break
        case .event(_, let id, _): request.eventId = .init(value1: id)
        case .voice(_, let id, _): request.voiceRoomId = .init(value1: id)
        }
        switch try await generated.createReport(headers: .init(idempotencyKey: key), body: .json(request)) {
        case .created: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

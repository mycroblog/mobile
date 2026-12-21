import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func details(_ id: String, request: PostDetailRequest, cursor: String?) async throws -> PostDetailPage {
        switch request {
        case .history:
            switch try await generated.getStatusHistory(path: .init(id: id)) {
            case .ok(let response):
                let items = try response.body.json.items.map { edit in
                    let article = edit.article?.value1
                    let text = PostContentParser.blocks(
                        html: edit.content, emojis: edit.emojis.compactMap(CustomEmoji.init)
                    ).plainText
                    let body =
                        [article?.summary, text].compactMap { $0 } + edit.mediaAttachments.compactMap(\.description)
                    return PostDetailEntry(
                        title: article?.title ?? "", body: body.filter { !$0.isEmpty }.joined(separator: "\n"),
                        warning: edit.spoilerText, date: edit.createdAt)
                }
                return PostDetailPage(items)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .translation(let language):
            switch try await generated.translateStatus(
                path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString),
                body: .json(.init(targetLanguage: language)))
            {
            case .ok(let response):
                let result = try response.body.json
                let languages = result.sourceLanguage + " → " + result.language
                let title = [languages, result.provider?.name].compactMap { $0 }.joined(separator: " · ")
                let text = PostContentParser.blocks(html: result.content, emojis: []).plainText
                let body = [text] + result.pollOptions + result.mediaAttachments.map(\.description)
                return PostDetailPage([
                    PostDetailEntry(
                        title: title, body: body.filter { !$0.isEmpty }.joined(separator: "\n"),
                        warning: result.spoilerText)
                ])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .reactions:
            switch try await generated.listStatusReactions(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                let items = page.value2.items.map {
                    PostDetailEntry(
                        title: "@" + $0.account.acct, date: $0.createdAt, profileID: $0.account.id,
                        reaction: PostReaction($0.emoji))
                }
                return PostDetailPage(items, nextCursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .quotes:
            switch try await generated.listStatusQuotes(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                let items = page.value2.items.map { status in
                    let warnings = (status.filtered.map { $0.filter.title } + [status.spoilerText]).filter {
                        !$0.isEmpty
                    }
                    let text =
                        warnings.isEmpty
                        ? PostContentParser.blocks(html: status.content, emojis: []).plainText
                        : warnings.joined(separator: " · ")
                    return PostDetailEntry(
                        title: "@" + status.account.acct, body: text, date: status.createdAt,
                        postID: status.id, approved: status.quote?.value1.state == .accepted)
                }
                return PostDetailPage(items, nextCursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func revokeQuote(_ id: String, quoteID: String) async throws {
        switch try await generated.revokeStatusQuoteApproval(
            path: .init(id: id, quoteId: quoteID), headers: .init(idempotencyKey: UUID().uuidString))
        {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

extension APIClient {
    static func policyChange(_ kind: String, _ rule: PostRule) throws -> Components.Schemas.InteractionPolicyChange {
        guard let automatic = Components.Schemas.InteractionAudience(rawValue: rule.automatic.rawValue) else {
            throw TimelineLoadError.invalidAnswer
        }
        var result = Components.Schemas.InteractionRule(automatic: automatic)
        if let manual = rule.manual {
            guard rule.wider.contains(manual),
                let value = Components.Schemas.InteractionAudience(rawValue: manual.rawValue)
            else { throw TimelineLoadError.invalidAnswer }
            result.manual = .init(value1: value)
        }
        switch kind {
        case "reply": return .init(reply: result)
        case "announce": return .init(announce: .init(value1: result))
        case "quote": return .init(quote: result)
        default: throw TimelineLoadError.invalidAnswer
        }
    }
}

import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func lists() async throws -> [AccountList] {
        switch try await generated.listLists() {
        case .ok(let response):
            return try response.body.json.items.map {
                AccountList(id: $0.id, name: $0.name, count: $0.membersCount)
            }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func followedTags() async throws -> [FollowedTag] {
        switch try await generated.listFollowedTags() {
        case .ok(let response): return try response.body.json.items.map { FollowedTag(name: $0.name) }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func filters() async throws -> [KeywordRule] {
        switch try await generated.listKeywordFilters() {
        case .ok(let response):
            return try response.body.json.items.map { item in
                var value = KeywordRule(id: item.id)
                value.title = item.title
                value.hide = item.action == .hide
                value.contexts = Set(item.contexts.compactMap { KeywordRule.Context(rawValue: $0.rawValue) })
                value.words = item.keywords.map { .init(text: $0.keyword, whole: $0.wholeWord) }
                value.expires = item.expiresAt
                return value
            }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func announcements() async throws -> [ServerAnnouncement] {
        switch try await generated.listAnnouncements() {
        case .ok(let response):
            return try response.body.json.items.map {
                ServerAnnouncement(
                    id: $0.id, title: $0.title, content: PostContentParser.blocks(html: $0.content, emojis: []),
                    published: $0.publishedAt, read: $0.read)
            }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func requests(_ kind: AccountRequestKind, cursor: String?) async throws -> ItemsPage<AccountRequest> {
        switch kind {
        case .notifications:
            switch try await generated.listNotificationRequests(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map { AccountRequest($0) }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .interaction(let filter):
            let selection = filter.flatMap { Components.Schemas.InteractionKind(rawValue: $0) }
            switch try await generated.listInteractionRequests(query: .init(kind: selection, cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    page.value2.items.map { item in
                        AccountRequest(
                            id: item.id, account: Account(item.account.value1), kind: item.kind.rawValue,
                            original: item.status.value1.id,
                            post: item.interactingStatus.flatMap { PostPage(status: $0.value1).items.first })
                    }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    public func reports(cursor: String?) async throws -> ItemsPage<FiledReport> {
        switch try await generated.listOwnReports(query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(
                page.value2.items.map { item in
                    FiledReport(
                        id: item.id, account: item.targetAccount.map { Account($0.value1) },
                        category: item.category.rawValue, comment: item.comment, state: item.state.rawValue,
                        filed: item.filedAt, statuses: item.statusIds, room: item.voiceRoomId?.value1,
                        event: item.eventId?.value1)
                }, cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func updateCommunity(_ action: CommunityAction, key: String) async throws {
        switch action {
        case .followRequest(let id, true):
            switch try await generated.acceptFollowRequest(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .followRequest(let id, false):
            switch try await generated.rejectFollowRequest(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .request(.notifications, let id, true):
            switch try await generated.acceptNotificationRequest(
                path: .init(id: id), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .request(.notifications, let id, false):
            switch try await generated.dismissNotificationRequest(
                path: .init(id: id), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .request(.interaction, let id, true):
            switch try await generated.acceptInteractionRequest(
                path: .init(id: id), headers: .init(idempotencyKey: key))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .request(.interaction, let id, false):
            switch try await generated.rejectInteractionRequest(
                path: .init(id: id), headers: .init(idempotencyKey: key))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .tag(let tag, true):
            switch try await generated.followTag(path: .init(hashtag: tag), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .tag(let tag, false):
            switch try await generated.unfollowTag(path: .init(hashtag: tag), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .saveList(nil, let name):
            switch try await generated.createList(headers: .init(idempotencyKey: key), body: .json(.init(name: name))) {
            case .created: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .saveList(let id?, let name):
            switch try await generated.updateList(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(name: name)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .deleteList(let id):
            switch try await generated.deleteList(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .member(let id, let account, true):
            switch try await generated.addListAccount(
                path: .init(id: id, accountId: account), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .member(let id, let account, false):
            switch try await generated.removeListAccount(
                path: .init(id: id, accountId: account), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .markAnnouncementRead(let id):
            switch try await generated.markAnnouncementRead(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .deleteFilter(let id):
            switch try await generated.deleteKeywordFilter(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .saveFilter(let filter):
            guard filter.valid else { throw TimelineLoadError.invalidAnswer }
            let request = Components.Schemas.KeywordFilterRequest(
                title: filter.title, action: filter.hide ? .hide : .warn,
                contexts: KeywordRule.Context.allCases.filter { filter.contexts.contains($0) }
                    .compactMap { Components.Schemas.KeywordFilterContext(rawValue: $0.rawValue) },
                keywords: filter.words.map { .init(keyword: $0.text, wholeWord: $0.whole) }, expiresAt: filter.expires)
            if filter.id.isEmpty {
                switch try await generated.createKeywordFilter(
                    headers: .init(idempotencyKey: key), body: .json(request))
                {
                case .created: return
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            }
            switch try await generated.updateKeywordFilter(
                path: .init(id: filter.id), headers: .init(idempotencyKey: key), body: .json(request))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }
}

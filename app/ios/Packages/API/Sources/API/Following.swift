import Domain
import Foundation
import GeneratedAPI

extension ServerAnnouncement {
    init(_ value: Components.Schemas.Announcement) {
        self.init(
            id: value.id, title: value.title, content: PostContentParser.blocks(html: value.content, emojis: []),
            published: value.publishedAt, read: value.read)
        ended = value.ended
        endsAt = value.endsAt
        revised = value.revisedAt
    }
}

extension APIClient {
    public func announcementHistory(cursor: String?) async throws -> ItemsPage<ServerAnnouncement> {
        switch try await generated.listAnnouncementHistory(query: .init(cursor: cursor)) {
        case .ok(let response):
            let page = try response.body.json
            return ItemsPage(page.value2.items.map(ServerAnnouncement.init), cursor: page.value1.nextCursor)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func announcement(_ id: String) async throws -> ServerAnnouncement {
        switch try await generated.getAnnouncement(path: .init(id: id)) {
        case .ok(let response): return ServerAnnouncement(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func tagInfo(_ name: String) async throws -> TagInfo {
        switch try await generated.getTag(path: .init(hashtag: name)) {
        case .ok(let response):
            let tag = try response.body.json
            let url = URL(string: tag.url)
            return TagInfo(
                name: tag.name, url: url?.scheme == "https" || url?.scheme == "http" ? url : nil,
                following: tag.following)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func memberships(account: String) async throws -> [AccountList] {
        switch try await generated.listAccountLists(path: .init(id: account)) {
        case .ok(let response):
            return try response.body.json.items.map { AccountList(id: $0.id, name: $0.name, count: $0.membersCount) }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func listInfo(_ id: String) async throws -> AccountList {
        switch try await generated.getList(path: .init(id: id)) {
        case .ok(let response):
            let item = try response.body.json
            return AccountList(id: item.id, name: item.name, count: item.membersCount)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func showBoosts(_ show: Bool, by account: String) async throws -> Relationship {
        // The preferences endpoint would create a follow if the account was unfollowed elsewhere.
        guard try await relationship(account).following else { throw TimelineLoadError.notFound }
        switch try await generated.followAccount(
            path: .init(id: account),
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(.init(showBoosts: show)))
        {
        case .ok(let response): return Relationship(try response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

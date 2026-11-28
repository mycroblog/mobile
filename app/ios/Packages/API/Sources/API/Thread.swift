// `GET /statuses/{id}` and `GET /statuses/{id}/context`: a post and the thread around it, read without signing in, as
// the records the store keeps (ADR-0008 §2).
import Domain
import Foundation
import GeneratedAPI
import OpenAPIRuntime

extension APIClient {
    /// The post `id`: a page of one entry, with its boosted post when it is a boost, and their authors.
    ///
    /// - Throws: A ``TimelineLoadError`` (`.notFound` when the post is gone or the reader may not see it), or
    ///   `CancellationError` when the task was cancelled.
    public func post(id: String) async throws -> PostPage {
        do {
            switch try await generated.getStatus(path: .init(id: id)) {
            case .ok(let ok):
                return PostPage(status: try ok.body.json)
            case .default(let status, let answer):
                throw Self.timelineError(status: status, answer)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    /// The thread around the post `id`: its ancestors and its descendants.
    ///
    /// - Throws: A ``TimelineLoadError`` (`.notFound` when the post is gone or the reader may not see it), or
    ///   `CancellationError` when the task was cancelled.
    public func context(of id: String) async throws -> ThreadContext {
        do {
            switch try await generated.getStatusContext(path: .init(id: id)) {
            case .ok(let ok):
                return ThreadContext(try ok.body.json)
            case .default(let status, let answer):
                throw Self.timelineError(status: status, answer)
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }
}

private func makeDecoder() -> JSONDecoder {
    let decoder = JSONDecoder()
    let transcoder = RFC3339DateTranscoder()
    decoder.dateDecodingStrategy = .custom { decoder in
        try transcoder.decode(decoder.singleValueContainer().decode(String.self))
    }
    return decoder
}

extension PostPage {
    /// The page of one post of `json`, an answer of `GET /statuses/{id}` (shared/fixtures/thread/status.json).
    public init(decodingStatusJSON json: Data) throws {
        self.init(status: try makeDecoder().decode(Components.Schemas.Status.self, from: json))
    }

    package init(status: Components.Schemas.Status) {
        var posts: [Post] = []
        var accounts: [Account] = []
        if let boost = status.boost {
            posts.append(Post(boost))
            accounts.append(Account(boost.account))
        }
        posts.append(Post(status))
        if !accounts.contains(where: { $0.id == status.account.id }) { accounts.append(Account(status.account)) }
        self.init(posts: posts, accounts: accounts, entryIDs: [status.id], nextCursor: nil)
    }
}

extension ThreadContext {
    /// The thread of `json`, an answer of `GET /statuses/{id}/context` (shared/fixtures/thread/context.json).
    public init(decodingJSON json: Data) throws {
        self.init(try makeDecoder().decode(Components.Schemas.StatusContext.self, from: json))
    }

    package init(_ context: Components.Schemas.StatusContext) {
        var posts: [Post] = []
        var accounts: [String: Account] = [:]
        for status in context.ancestors + context.descendants {
            if let boost = status.boost {
                posts.append(Post(boost))
                accounts[boost.account.id] = Account(boost.account)
            }
            posts.append(Post(status))
            accounts[status.account.id] = Account(status.account)
        }
        self.init(
            posts: posts,
            accounts: Array(accounts.values).sorted { $0.id < $1.id },
            ancestorIDs: context.ancestors.map(\.id),
            descendantIDs: context.descendants.map(\.id))
    }
}

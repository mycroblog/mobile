import Domain
import Foundation
import GeneratedAPI
import HTTPTypes
import OpenAPIRuntime

extension PostDraft {
    package func attachments(_ ids: [String]) -> [Components.Schemas.StatusMediaItem] {
        let existing = (savedMedia ?? []).map {
            Components.Schemas.StatusMediaItem(id: $0.id, description: $0.description)
        }
        return existing + zip(media, ids).map { .init(id: $1, description: $0.description) }
    }
}

extension SavedMedia {
    fileprivate init(_ value: Components.Schemas.StatusMediaItem) {
        self.init(id: value.id, description: value.description ?? "")
    }
}

extension SavedDraft {
    package init(_ value: Components.Schemas.Draft, tag: String? = nil) throws {
        var draft = PostDraft(replyTo: value.inReplyToId)
        draft.serverID = value.id
        draft.serverETag = tag
        draft.scheduledAt = value.scheduledAt
        draft.text = value.text
        draft.spoilerText = value.spoilerText
        draft.language = value.language ?? ""
        draft.sensitive = value.sensitive
        draft.visibility = PostVisibility(rawValue: value.visibility.rawValue) ?? .direct
        if draft.replyTo != nil || draft.visibility == .direct { draft.replyVisibility = draft.visibility }
        draft.quoteID = value.quotedStatusId
        draft.policyJSON = try value.interactionPolicy.map { try JSONEncoder().encode($0.value1) }
        draft.savedMedia = value.media.map(SavedMedia.init)
        if let article = value.article?.value1 {
            draft.article = ArticleDraft(
                title: article.title, summary: article.summary, tags: article.tags.joined(separator: " "))
            draft.savedMedia = article.cover.map { [SavedMedia($0.value1)] } ?? []
        }
        if let poll = value.poll {
            var settings = DraftPollSettings()
            settings.options = poll.options
            settings.expiresIn = poll.expiresIn
            settings.multiple = poll.multiple ?? false
            settings.hideTotals = poll.hideTotals ?? false
            draft.poll = settings
        }
        self.init(
            id: value.id, draft: draft, updated: value.updatedAt,
            failure: value.lastSchedule.flatMap { ScheduleFailure($0.value1) })
    }
}

extension ScheduleFailure {
    fileprivate init?(_ value: Components.Schemas.DraftScheduleOutcome) {
        guard value.outcome == .failed else { return nil }
        switch value.reason {
        case .restricted: self = .restricted
        case .replyUnavailable: self = .replyUnavailable
        case .quoteUnavailable: self = .quoteUnavailable
        case .mediaUnavailable: self = .mediaUnavailable
        case .invalid: self = .invalid
        case .rejected: self = .rejected
        case .unrecognized, nil: self = .unknown
        }
    }
}

extension APIClient {
    public func drafts(scheduled: Bool?, cursor: String?) async throws -> ItemsPage<SavedDraft> {
        switch try await generated.listDrafts(query: .init(cursor: cursor, scheduled: scheduled)) {
        case .ok(let response):
            let page = try response.body.json
            return try ItemsPage(page.value2.items.map { try SavedDraft($0) }, cursor: page.value1.nextCursor)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func serverDraft(_ id: String) async throws -> SavedDraft {
        switch try await generated.getDraft(path: .init(id: id)) {
        case .ok(let response):
            guard let tag = response.headers.eTag, !tag.isEmpty else { throw TimelineLoadError.invalidAnswer }
            return try SavedDraft(response.body.json, tag: tag)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func saveDraft(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> String {
        try await saveDraftVersion(draft, mediaIDs: mediaIDs, key: key).id
    }

    public func saveDraftVersion(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> DraftVersion {
        guard draft.hasValidQuoteVisibility, draft.eventID == nil, draft.editingArticleID == nil,
            draft.article == nil || draft.canBeArticle, draft.media.count == mediaIDs.count,
            let visibility = Components.Schemas.Visibility(rawValue: draft.visibility.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        try await applyFocus(draft, ids: mediaIDs, key: key)
        let media = draft.attachments(mediaIDs)
        let policy = try draft.policyJSON.map {
            try JSONDecoder().decode(Components.Schemas.InteractionPolicyChange.self, from: $0)
        }
        let request = Components.Schemas.DraftRequest(
            text: draft.text, spoilerText: draft.article == nil ? draft.spoilerText : nil, sensitive: draft.sensitive,
            language: draft.language.isEmpty ? nil : draft.language, visibility: visibility,
            inReplyToId: draft.replyTo.map { .init(value1: $0) },
            quotedStatusId: draft.quoteID.map { .init(value1: $0) },
            interactionPolicy: policy.map { .init(value1: $0) },
            media: media.isEmpty || draft.article != nil ? nil : .init(value1: media),
            poll: draft.poll.map {
                .init(options: $0.options, expiresIn: $0.expiresIn, multiple: $0.multiple, hideTotals: $0.hideTotals)
            },
            article: draft.article.map {
                .init(
                    title: $0.title, summary: $0.summary, cover: media.first.map { .init(value1: $0) },
                    tags: $0.hashtags)
            })
        if let id = draft.serverID {
            guard let tag = draft.serverETag, !tag.isEmpty else { throw TimelineLoadError.invalidAnswer }
            switch try await generated.updateDraft(
                path: .init(id: id), headers: .init(ifMatch: tag, idempotencyKey: key), body: .json(request))
            {
            case .ok(let response): return DraftVersion(id: try response.body.json.id, tag: response.headers.eTag)
            case .default(let status, let response): throw Self.timelineError(status: status, response)
            }
        }
        switch try await generated.createDraft(headers: .init(idempotencyKey: key), body: .json(request)) {
        case .created(let response): return DraftVersion(id: try response.body.json.id, tag: response.headers.eTag)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func scheduleDraft(_ id: String, at date: Date, key: String) async throws {
        switch try await generated.scheduleDraft(
            path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(publishAt: date)))
        {
        case .ok: return
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func publishDraft(_ id: String, key: String) async throws -> PostPage {
        switch try await generated.publishDraft(path: .init(id: id), headers: .init(idempotencyKey: key)) {
        case .created(let response): return PostPage(status: try response.body.json)
        case .unprocessableContent(let response):
            throw Self.rejection(try response.body.applicationProblemJson)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func mediaPreview(_ id: String) async throws -> URL? {
        switch try await generated.getMedia(path: .init(id: id)) {
        case .ok(let response): return try response.body.json.previewUrl.flatMap { URL(string: $0) }
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func unscheduleDraft(_ id: String) async throws {
        switch try await generated.unscheduleDraft(
            path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString))
        {
        case .ok: return
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func deleteDraft(_ id: String) async throws {
        switch try await generated.deleteDraft(path: .init(id: id), headers: .init(idempotencyKey: UUID().uuidString)) {
        case .noContent: return
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func preview(_ draft: PostDraft) async throws -> ArticlePreview {
        switch try await generated.previewArticle(body: .json(.init(text: draft.text, summary: draft.article?.summary)))
        {
        case .ok(let response):
            let value = try response.body.json
            return ArticlePreview(
                content: PostContentParser.blocks(html: value.content, emojis: []),
                summary: value.summary, bytes: value.bytes, maxBytes: value.maxBytes, images: value.images,
                maxImages: value.maxImages)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func articleSource(_ post: Post) async throws -> PostDraft {
        switch try await generated.getStatusSource(path: .init(id: post.id)) {
        case .ok(let response):
            let value = try response.body.json
            guard let source = value.article?.value1 else { throw TimelineLoadError.invalidAnswer }
            var draft = PostDraft()
            draft.article = ArticleDraft(
                title: source.title, summary: source.summary, tags: source.tags.joined(separator: " "))
            draft.editingArticleID = post.id
            draft.text = value.text
            draft.language = value.language
            draft.sensitive = post.isSensitive
            draft.visibility = post.visibility
            draft.savedMedia = source.cover.map { [SavedMedia($0.value1)] }
            return draft
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }

    public func publishArticle(_ draft: PostDraft, mediaIDs: [String], key: String) async throws -> PostPage {
        guard draft.canBeArticle, let article = draft.article, draft.serverID == nil,
            draft.media.count == mediaIDs.count,
            let visibility = Components.Schemas.Visibility(rawValue: draft.visibility.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        try await applyFocus(draft, ids: mediaIDs, key: key)
        let cover = draft.attachments(mediaIDs).first.map { Components.Schemas.ArticleCoverInput(value1: $0) }
        if let id = draft.editingArticleID {
            let request = Components.Schemas.EditArticleRequest(
                title: article.title, summary: article.summary, cover: cover,
                text: draft.text, tags: article.hashtags,
                // Without a language the server would give the article the account's default.
                language: LanguageNames.chosen(draft.language) ?? LanguageNames.undetermined, sensitive: draft.sensitive
            )
            switch try await generated.editArticle(
                path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
            {
            case .ok(let response): return PostPage(status: try response.body.json)
            case .default(let status, let response): throw Self.timelineError(status: status, response)
            }
        }
        let request = Components.Schemas.CreateArticleRequest(
            title: article.title, summary: article.summary, cover: cover,
            text: draft.text, tags: article.hashtags, language: draft.language.isEmpty ? nil : draft.language,
            visibility: .init(value1: visibility),
            sensitive: draft.sensitive,
            interactionPolicy: try draft.policyJSON.map {
                .init(value1: try JSONDecoder().decode(Components.Schemas.InteractionPolicyChange.self, from: $0))
            })
        switch try await generated.createArticle(headers: .init(idempotencyKey: key), body: .json(request)) {
        case .created(let response): return PostPage(status: try response.body.json)
        case .unprocessableContent(let response):
            throw Self.rejection(try response.body.applicationProblemJson)
        case .default(let status, let response): throw Self.timelineError(status: status, response)
        }
    }
}

/// The OpenAPI runtime URI-encodes the quotes in a header parameter. HTTP entity tags are quoted verbatim.
struct DraftVersionMiddleware: ClientMiddleware {
    @concurrent func intercept(
        _ request: HTTPRequest, body: HTTPBody?, baseURL: URL, operationID: String,
        next: @concurrent @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        var request = request
        if operationID == "updateDraft", let encoded = request.headerFields[.ifMatch], encoded.hasPrefix("%22") {
            guard let tag = encoded.removingPercentEncoding, tag.last == "\"", tag.count >= 2,
                tag.dropFirst().dropLast().utf8.allSatisfy({ $0 == 33 || (35...126).contains($0) })
            else { throw TimelineLoadError.invalidAnswer }
            request.headerFields[.ifMatch] = tag
        }
        return try await next(request, body, baseURL)
    }
}

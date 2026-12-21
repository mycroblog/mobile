import Domain
import Foundation
import GeneratedAPI

extension APIClient {
    public func postingDefaults() async throws -> PostingDefaults {
        try await postingDefaults(using: instance())
    }

    public func postingDefaults(using instance: Instance) async throws -> PostingDefaults {
        switch try await generated.getPreferences() {
        case .ok(let response):
            let value = try response.body.json
            let rules = try JSONDecoder().decode(
                [String: PostRule].self, from: JSONEncoder().encode(value.defaultInteractionPolicy.value1))
            var settings = PostingDefaults(
                visibility: PostVisibility(rawValue: value.defaultVisibility.rawValue) ?? .private,
                language: value.defaultPostLanguage == "und" ? "" : value.defaultPostLanguage,
                requireDescription: value.requireMediaDescription || instance.requireMediaDescription == true,
                singleUser: instance.isSingleUser, limit: instance.maxPostCharacters, rules: rules,
                locale: value.localeFollowsBrowser ? nil : value.locale,
                timeZone: value.timeZoneFollowsBrowser ? nil : value.timeZone)
            settings.restrictedArticles = instance.restrictedArticles
            return settings
        case .default(let status, let error): throw Self.timelineError(status: status, error)
        }
    }

    public func composerEmojis() async throws -> [ComposerEmoji] {
        switch try await generated.listCustomEmojis() {
        case .ok(let response):
            return try response.body.json.items.map { item in
                let image = URL(string: item.url)
                let still = URL(string: item.staticUrl)
                return ComposerEmoji(
                    shortcode: item.shortcode, aliases: item.aliases, category: item.category,
                    image: image?.scheme == "https" ? image : nil,
                    staticImage: still?.scheme == "https" ? still : nil)
            }
        case .default(let status, let error): throw Self.timelineError(status: status, error)
        }
    }

    public func preview(_ id: String) async throws -> TimelineItem {
        guard let item = try await post(id: id).items.first else { throw TimelineLoadError.notFound }
        let relation = try await relationship(item.author.id)
        guard !relation.blocking, !relation.muting else { throw TimelineLoadError.notFound }
        if item.author.isRemote {
            guard let domain = item.author.handle?.dropFirst().split(separator: "@").last?.lowercased() else {
                throw TimelineLoadError.notFound
            }
            var cursor: String?
            var seen = Set<String>()
            repeat {
                switch try await generated.listDomainMutes(query: .init(cursor: cursor)) {
                case .ok(let response):
                    let page = try response.body.json
                    if page.value2.items.contains(where: {
                        let name = $0.domain.lowercased()
                        return domain == name || domain.hasSuffix("." + name)
                    }) {
                        throw TimelineLoadError.notFound
                    }
                    cursor = page.value1.nextCursor
                    if let cursor, !seen.insert(cursor).inserted { throw TimelineLoadError.invalidAnswer }
                case .default(let status, let error): throw Self.timelineError(status: status, error)
                }
            } while cursor != nil
        }
        return item
    }

    public func sharedDraft(_ link: SharedLink, as account: SignedInAccount, defaults: PostingDefaults) async throws
        -> PostDraft
    {
        guard account.origin == origin, !account.needsSignIn else { throw TimelineLoadError.invalidAnswer }
        var item: TimelineItem?
        if let target = link.target {
            if link.isURI, let url = URL(string: target), url.scheme == "https", url.host() != nil,
                url.user() == nil, url.password() == nil
            {
                switch try await generated.lookupStatus(query: .init(uri: target)) {
                case .ok(let response): item = PostPage(status: try response.body.json).items.first
                case .default(let status, let error):
                    if status != 404 { throw Self.timelineError(status: status, error) }
                }
            } else if !link.isURI, target != ".", target != "..", !target.contains("/") {
                do { item = try await post(id: target).items.first } catch TimelineLoadError.notFound {}
            }
        }
        if let post = item?.post {
            guard post.eventID == nil, post.unshownParts?.contains(.eventBoard) != true,
                link.isReply
                    ? post.actions?.allowsReply != false
                    : post.canQuote(by: account.accountID)
            else {
                throw TimelineLoadError.invalidAnswer
            }
        }
        var draft = PostDraft(replyTo: link.isReply ? item?.post.id : nil)
        draft.separateDraft = true
        draft.missingTarget = link.target != nil && item == nil
        draft.quoteID = link.isReply ? nil : item?.post.id
        if !link.isReply {
            draft.quoteIsRemote = item?.author.isRemote
            draft.quoteVisibility = item?.post.visibility
        }
        draft.needsApproval =
            link.isReply ? item?.post.actions?.requiresReplyApproval : item?.post.actions?.requiresQuoteApproval
        draft.replyVisibility = item?.post.visibility
        draft.text = link.text
        draft.apply(defaults, requested: draft.missingTarget == true ? .private : link.visibility)
        if let item, link.isReply, item.post.visibility == .direct, item.author.id != account.accountID,
            let handle = item.author.handle
        {
            draft.text = handle + " " + draft.text
        }
        return draft
    }
}

extension APIClient {
    @concurrent public func articleImage(_ file: URL, mime: String) async throws -> String {
        guard file.isFileURL, mime.hasPrefix("image/") else { throw TimelineLoadError.invalidAnswer }
        let media = DraftMedia(id: UUID().uuidString, name: file.lastPathComponent, mimeType: mime)
        let body = FileManager.default.temporaryDirectory.appending(component: media.id)
        defer { try? FileManager.default.removeItem(at: body) }
        try Self.stageUpload(media, from: file, to: body)
        return try await uploadArticleImage(media, body: body)
    }

    public func uploadArticleImage(_ media: DraftMedia, body: URL) async throws -> String {
        let request = try await uploadRequest(for: media, key: "article." + media.id)
        let (data, response) = try await session.upload(for: request, fromFile: body, delegate: ArticleRedirectGuard())
        guard let http = response as? HTTPURLResponse else { throw TimelineLoadError.invalidAnswer }
        return try Self.uploadedMediaID(response: http, data: data)
    }
}

private final class ArticleRedirectGuard: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

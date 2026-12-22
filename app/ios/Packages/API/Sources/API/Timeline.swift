// The home, local and federated timelines as the records the store keeps (ADR-0008 §2). The content of each post
// is parsed here, once, off the main thread.
import Domain
import Foundation
import GeneratedAPI
import HTTPTypes
import OpenAPIRuntime

extension APIClient {
    /// A page of the timeline `timeline`: the newest, or the one older than `cursor`.
    ///
    /// - Throws: A ``TimelineLoadError``, or `CancellationError` when the task was cancelled.
    public func page(of timeline: PublicTimeline, cursor: String? = nil, limit: Int? = nil) async throws -> PostPage {
        do {
            switch timeline {
            case .home:
                switch try await generated.getHomeTimeline(query: .init(cursor: cursor, limit: limit)) {
                case .ok(let ok):
                    return try PostPage(ok.body.json)
                case .default(let status, let answer):
                    throw Self.timelineError(status: status, answer)
                }
            case .local:
                switch try await generated.getLocalTimeline(query: .init(cursor: cursor, limit: limit)) {
                case .ok(let ok):
                    return try PostPage(ok.body.json)
                case .default(let status, let answer):
                    throw Self.timelineError(status: status, answer)
                }
            case .federated:
                switch try await generated.getFederatedTimeline(query: .init(cursor: cursor, limit: limit)) {
                case .ok(let ok):
                    return try PostPage(ok.body.json)
                case .default(let status, let answer):
                    throw Self.timelineError(status: status, answer)
                }
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    package static func timelineError(status: Int, _ answer: Components.Responses.Problem) -> TimelineLoadError {
        switch status {
        case 404: return .notFound
        case 429: return .rateLimited(retryAfter: answer.headers.retryAfter)
        default:
            switch answer.body {
            case .applicationProblemJson(let problem): return .problem(title: problem.title, status: problem.status)
            }
        }
    }

    /// What a failure of the generated client means to the screen; a cancellation is thrown again as itself, and so
    /// is an account that has no access token to give (``AuthenticationError``).
    package static func timelineError(_ error: any Error) throws -> TimelineLoadError {
        let underlying = (error as? ClientError)?.underlyingError ?? error
        if underlying is CancellationError || (underlying as? URLError)?.code == .cancelled {
            throw CancellationError()
        }
        if let authentication = underlying as? AuthenticationError {
            throw authentication
        }
        if underlying is URLError {
            return .unreachable
        }
        if let clientError = error as? ClientError {
            if clientError.response == nil { return .unreachable }
            // An answer the document does not describe, such as a 404 or a 429 without a problem document.
            switch clientError.response?.status.code {
            case 404: return .notFound
            case 429:
                let retryAfter = clientError.response?.headerFields[.retryAfter].flatMap { Int($0) }
                return .rateLimited(retryAfter: retryAfter)
            default: break
            }
        }
        return .invalidAnswer
    }
}

extension PostPage {
    /// The page of `json`, an answer of `GET /timelines/local` or `/federated` (shared/fixtures/timeline-page).
    public init(decodingJSON json: Data) throws {
        let decoder = JSONDecoder()
        let transcoder = RFC3339DateTranscoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            try transcoder.decode(decoder.singleValueContainer().decode(String.self))
        }
        try self.init(decoder.decode(Components.Schemas.StatusPage.self, from: json))
    }

    package init(_ page: Components.Schemas.StatusPage) {
        var posts: [Post] = []
        var accounts: [String: Account] = [:]
        func add(_ status: Components.Schemas.Status) {
            if let boost = status.boost { add(boost) }
            posts.append(Post(status))
            accounts[status.account.id] = Account(status.account)
        }
        for status in page.value2.items { add(status) }
        self.init(
            posts: posts,
            accounts: Array(accounts.values).sorted { $0.id < $1.id },
            entryIDs: page.value2.items.map(\.id),
            nextCursor: page.value1.nextCursor
        )
    }
}

extension Post {
    package init(_ status: Components.Schemas.Status, includingQuote: Bool = true) {
        let emojis = status.emojis.compactMap { CustomEmoji($0) }
        self.init(
            id: status.id,
            accountID: status.account.id,
            boostOf: status.boost?.id,
            inReplyToID: status.inReplyToId,
            visibility: PostVisibility(rawValue: status.visibility.rawValue) ?? .direct,
            url: status.url.flatMap(URL.init(string:)),
            createdAt: status.createdAt,
            editedAt: status.editedAt,
            contentWarning: status.spoilerText.isEmpty
                ? nil : PostContentParser.runs(text: status.spoilerText, emojis: emojis),
            content: PostContentParser.blocks(html: status.content, emojis: emojis),
            isSensitive: status.sensitive,
            media: status.mediaAttachments.map { MediaAttachment($0) },
            omittedMediaCount: status.omittedMediaCount ?? 0,
            counts: PostCounts(
                replies: status.repliesCount,
                boosts: status.boostsCount,
                favourites: status.favouritesCount
            ),
            unshownParts: nil
        )
        language = status.language
        followedTags = status.followedTags
        if let value = status.card, let destination = URL(string: value.url),
            let scheme = destination.scheme?.lowercased(), ["https", "http"].contains(scheme)
        {
            card = PostLinkCard(
                url: destination, title: value.title, description: value.description,
                site: [value.siteName, value.authorName].compactMap { $0 }.filter { !$0.isEmpty }.joined(
                    separator: " · "),
                image: value.image.flatMap { URL(string: $0.url) }, alt: value.image?.description)
        }
        if let value = status.article {
            article = PostArticle(title: value.title, summary: value.summary)
            if let cover = value.cover?.value1 { media = [MediaAttachment(cover)] }
        }
        if !status.filtered.isEmpty { filterTitles = status.filtered.map { $0.filter.title } }
        eventID = status.eventBoard?.value1.eventId
        voiceRoomID = status.voiceRoom?.id
        let summary = status.reactions.map {
            PostReaction($0.value1, count: $0.value2.count, me: $0.value2.me == true)
        }
        reactions = summary
        if status.favourited != nil || status.boosted != nil || status.bookmarked != nil || status.visibility == .direct
            || status.reactions.contains(where: { $0.value2.me != nil })
        {
            actions = PostActions(
                favourited: status.favourited == true, boosted: status.boosted == true,
                bookmarked: status.bookmarked == true,
                allowsBoost: status.permissions?.value1.announce.value1 != .denied && status.visibility != .direct,
                allowsReply: status.permissions?.value1.reply.value1 != .denied,
                mentions: Dictionary(
                    status.mentions.map { ($0.id, "@" + $0.acct) }, uniquingKeysWith: { first, _ in first }))
        }
        actions?.mentionLinks = Dictionary(
            status.mentions.map { ($0.url, $0.id) }, uniquingKeysWith: { first, _ in first })
        actions?.requiresReplyApproval = status.permissions?.value1.reply.value1 == .pending
        actions?.requiresQuoteApproval = status.permissions?.value1.quote.value1 == .pending
        actions?.requiresBoostApproval = status.permissions?.value1.announce.value1 == .pending
        actions?.pendingBoost = status.boostApproval?.value1 == .pending
        actions?.approval = status.approval?.value1.rawValue
        actions?.pinned = status.pinned
        actions?.muted = status.muted
        actions?.reaction = summary.first(where: \.me)?.name
        actions?.allowsQuote = status.permissions?.value1.quote.value1 != .denied
        if includingQuote, let payload = status.quote?.value1 {
            let state = payload.state.rawValue
            var item: TimelineItem?
            if let source = payload.quotedStatus,
                ["accepted", "legacy", "muted_account", "blocked_domain"].contains(state),
                source.account.unavailable != true
            {
                item = TimelineItem(
                    id: source.id, post: Post(source, includingQuote: false), author: Account(source.account))
            }
            let preview = PostQuote(state: state, source: item)
            quote = preview
            actions?.quotedPostID = preview.postID
            actions?.quoteState = state
        }
        if let policy = status.interactionPolicy?.value1 {
            actions?.rules = ["reply": policy.reply, "announce": policy.announce.value1, "quote": policy.quote]
                .compactMapValues {
                    guard let value = PostRule.Audience(rawValue: $0.automatic.rawValue) else { return nil }
                    return PostRule(
                        automatic: value, manual: $0.manual.flatMap { PostRule.Audience(rawValue: $0.value1.rawValue) })
                }
        }
        if let value = status.poll {
            poll = PostPoll(
                id: value.id, options: value.options.map { .init(title: $0.title, votes: $0.votesCount) },
                multiple: value.multiple, voted: value.voted == true, ownVotes: value.ownVotes ?? [],
                expired: value.expired,
                expiresAt: value.expiresAt, votes: value.votesCount)
            poll?.voters = value.votersCount
        }
    }

}

extension Account {
    package init(_ account: Components.Schemas.Account) {
        self.init(
            id: account.id,
            displayName: account.displayName,
            username: account.username,
            domain: account.domain,
            acct: account.acct,
            emojis: account.emojis.compactMap { CustomEmoji($0) },
            avatar: account.avatar.flatMap { URL(string: $0.animated?.small.url ?? $0.small.url) },
            url: URL(string: account.url)
        )
    }
}

extension MediaAttachment {
    package init(_ attachment: Components.Schemas.MediaAttachment) {
        let kind: MediaKind =
            switch attachment._type {
            case .image: .image
            case .gifv: .gifv
            case .video: .video
            case .audio: .audio
            case .unknown, .unrecognized: .unknown
            }
        var aspectRatio: Double?
        if let width = attachment.meta.width, let height = attachment.meta.height, width > 0, height > 0 {
            aspectRatio = Double(width) / Double(height)
        }
        self.init(
            id: attachment.id,
            kind: kind,
            description: attachment.description.flatMap { $0.isEmpty ? nil : $0 },
            preview: (attachment.variants?.animated?.medium.url ?? attachment.previewUrl).flatMap(URL.init(string:)),
            blurhash: attachment.blurhash,
            aspectRatio: aspectRatio,
            url: attachment.url.flatMap(URL.init(string:))
        )
    }
}

extension PostReaction {
    init(_ value: Components.Schemas.ReactionEmoji, count: Int = 1, me: Bool = false) {
        self.init(
            name: value.name, count: count, me: me, shortcode: value.shortcode, domain: value.domain,
            emoji: value.emoji.flatMap { CustomEmoji($0) })
    }
}

extension CustomEmoji {
    package init?(_ emoji: Components.Schemas.CustomEmoji) {
        guard let url = URL(string: emoji.url), let staticURL = URL(string: emoji.staticUrl) else { return nil }
        self.init(shortcode: emoji.shortcode, url: url, staticURL: staticURL)
    }
}

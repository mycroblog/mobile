import Domain
import Foundation
import GeneratedAPI

extension APIClient: SocialService {
    public func canSearchPosts() async throws -> Bool {
        switch try await generated.getInstance() {
        case .ok(let response): return try response.body.json.fullTextSearch.available
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func page(_ feed: SocialFeed, cursor: String? = nil) async throws -> SocialPage {
        switch feed {
        case .eventBoard(let id): return SocialPage(try await board(id, cursor: cursor))
        case .blocks:
            switch try await generated.listBlocks(query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .followRequests:
            switch try await generated.listFollowRequests(query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .mutes:
            switch try await generated.listMutes(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                var result = SocialPage(
                    entries: page.value2.items.map { .account(Account($0.account)) }, nextCursor: page.value1.nextCursor
                )
                for mute in page.value2.items {
                    result.mutes[mute.account.id] = MuteDetails(
                        hideNotifications: mute.hideNotifications, expiresAt: mute.expiresAt)
                }
                return result
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .list(let id):
            switch try await generated.getListTimeline(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(PostPage(try response.body.json))
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .members(let id):
            switch try await generated.listListAccounts(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .accounts(let query):
            return try await accountMatches(query)
        case .followedAccounts(let query):
            switch try await generated.searchAccounts(query: .init(q: query, following: true)) {
            case .ok(let response):
                return SocialPage(entries: try response.body.json.items.map { .account(Account($0)) })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .tags(let query):
            switch try await generated.searchTags(query: .init(q: query)) {
            case .ok(let response):
                return SocialPage(
                    entries: try response.body.json.items.map { .tag(name: $0.name, count: $0.statusesCount) })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .posts(let query):
            switch try await generated.searchStatuses(query: .init(q: query, cursor: cursor)) {
            case .ok(let response): return SocialPage(PostPage(try response.body.json))
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .hashtag(let tag):
            switch try await generated.getHashtagTimeline(path: .init(hashtag: tag), query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(PostPage(try response.body.json))
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .accountPosts(let id, let scope):
            var query = Operations.ListAccountStatuses.Input.Query(cursor: cursor)
            switch scope {
            case .posts: query.excludeReplies = true
            case .replies: break
            case .media: query.onlyMedia = true
            case .links: query.onlyLinks = true
            case .articles: query.articles = true
            case .tagged(let tag): query.tagged = tag
            }
            var page = try await profilePage(id, query)
            if cursor == nil, scope == .posts || scope == .replies {
                let pins = try await profilePage(id, .init(pinned: true))
                let ids = Set(pins.entryIDs)
                page.entryIDs = pins.entryIDs + page.entryIDs.filter { !ids.contains($0) }
                page.posts += pins.posts
                page.accounts += pins.accounts
                var result = SocialPage(page)
                result.pinnedIDs = ids
                return result
            }
            return SocialPage(page)
        case .followers(let id):
            switch try await generated.listAccountFollowers(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .following(let id):
            switch try await generated.listAccountFollowing(path: .init(id: id), query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .bookmarks:
            switch try await generated.listBookmarks(query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(PostPage(try response.body.json))
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .favourites:
            switch try await generated.listFavourites(query: .init(cursor: cursor)) {
            case .ok(let response): return SocialPage(PostPage(try response.body.json))
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .conversations:
            switch try await generated.listConversations(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return SocialPage(
                    entries: try page.value2.items.map { .conversation(try Conversation($0)) },
                    nextCursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
    }

    private func profilePage(_ id: String, _ query: Operations.ListAccountStatuses.Input.Query) async throws -> PostPage
    {
        switch try await generated.listAccountStatuses(path: .init(id: id), query: query) {
        case .ok(let response): return try PostPage(response.body.json.value1)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    private func accountMatches(_ query: String) async throws -> SocialPage {
        let name = query.hasPrefix("@") ? String(query.dropFirst()) : query
        let url = name.lowercased().hasPrefix("https://") || name.lowercased().hasPrefix("http://")
        var matches: [Account] = []
        if !url {
            switch try await generated.searchAccounts(query: .init(q: name)) {
            case .ok(let response): matches = try response.body.json.items.map { Account($0) }
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        let parts = name.split(separator: "@", omittingEmptySubsequences: false)
        let remote = parts.count == 2 && parts.allSatisfy { !$0.isEmpty && !$0.contains(where: { $0.isWhitespace }) }
        if url || (remote && !matches.contains { $0.handle?.lowercased() == "@" + name.lowercased() }) {
            var localName: String?
            if url, let link = URL(string: name), link.scheme == origin.scheme,
                link.host() == origin.host(), link.port == origin.port, link.pathComponents.count == 2,
                let component = link.pathComponents.last, component.hasPrefix("@"), component.count > 1,
                !component.dropFirst().contains("@")
            {
                localName = String(component.dropFirst())
            }
            switch try await generated.lookupAccount(query: .init(acct: localName ?? name, resolve: localName == nil)) {
            case .ok(let response):
                let match = Account(try response.body.json)
                matches.removeAll { $0.id == match.id }
                matches.insert(match, at: 0)
            case .default(let status, _) where status == 403 || status == 404: break
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        return SocialPage(entries: matches.map(SocialEntry.account))
    }

    public func profile(_ id: String?) async throws -> AccountProfile {
        if let id {
            switch try await generated.getAccount(path: .init(id: id)) {
            case .ok(let response): return AccountProfile(try response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        switch try await generated.verifyAccountCredentials() {
        case .ok(let response):
            var profile = AccountProfile(try response.body.json)
            if case .ok(let instance) = try? await generated.getInstance() {
                profile.editor?.aiPolicy = try? instance.body.json.aiUsage.rawValue
            }
            return profile
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func suggestedAccounts() async throws -> [Account] {
        switch try await generated.listAccountSuggestions() {
        case .ok(let response): return try response.body.json.items.map { Account($0.account) }
        case .default(404, _): return []
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func featuredTags(_ id: String) async throws -> [ProfileTag] {
        switch try await generated.listAccountFeaturedTags(path: .init(id: id)) {
        case .ok(let response):
            return try response.body.json.items.map {
                ProfileTag(name: $0.name, count: $0.statusesCount, lastUsed: $0.lastStatusAt)
            }
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func relationship(_ id: String) async throws -> Relationship {
        guard let value = try await relationships([id])[id] else { throw TimelineLoadError.invalidAnswer }
        return value
    }

    public func relationships(_ ids: [String]) async throws -> [String: Relationship] {
        var result: [String: Relationship] = [:]
        // The server answers for at most 40 accounts at a time.
        for start in stride(from: 0, to: ids.count, by: 40) {
            let batch = Array(ids[start..<min(start + 40, ids.count)])
            switch try await generated.getRelationships(query: .init(id: batch)) {
            case .ok(let response):
                for item in try response.body.json.items { result[item.id] = Relationship(item) }
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        try await readMutes(of: &result)
        return result
    }

    /// Fills in the settings of the mutes among `relationships`, which only the list of the mutes tells. A mute whose
    /// settings cannot be read keeps none.
    private func readMutes(of relationships: inout [String: Relationship]) async throws {
        var left = Set(relationships.filter(\.value.muting).keys)
        var cursor: String?
        while !left.isEmpty {
            guard let page = try? await page(.mutes, cursor: cursor) else {
                try Task.checkCancellation()
                return
            }
            for (id, details) in page.mutes where left.remove(id) != nil { relationships[id]?.mute = details }
            guard let next = page.nextCursor, next != cursor else { return }
            cursor = next
        }
    }

    public func changeRelationship(_ id: String, action: RelationshipAction) async throws -> Relationship {
        try await changeRelationship(id, action: action, key: UUID().uuidString)
    }

    public func changeRelationship(_ id: String, action: RelationshipAction, key: String) async throws -> Relationship {
        do {
            switch action {
            case .follow:
                switch try await generated.followAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unfollow:
                switch try await generated.unfollowAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .subscribe:
                switch try await generated.subscribeAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unsubscribe:
                switch try await generated.unsubscribeAccount(path: .init(id: id), headers: .init(idempotencyKey: key))
                {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .removeFollower:
                switch try await generated.removeFollower(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .setNote(let value):
                switch try await generated.setAccountNote(
                    path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(note: value)))
                {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .deleteNote:
                switch try await generated.deleteAccountNote(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .mute(let seconds, let hideNotifications):
                switch try await generated.muteAccount(
                    path: .init(id: id), headers: .init(idempotencyKey: key),
                    body: .json(.init(hideNotifications: hideNotifications, duration: seconds)))
                {
                case .ok(let response):
                    var relationship = Relationship(try response.body.json)
                    relationship.mute = MuteDetails(
                        hideNotifications: hideNotifications,
                        expiresAt: seconds > 0 ? Date.now.addingTimeInterval(TimeInterval(seconds)) : nil)
                    return relationship
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unmute:
                switch try await generated.unmuteAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .block:
                switch try await generated.blockAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unblock:
                switch try await generated.unblockAccount(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return Relationship(try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    public func conversation(_ id: String, markRead: Bool) async throws -> Conversation {
        if markRead {
            let key = UUID().uuidString
            switch try await generated.markConversationRead(path: .init(id: id), headers: .init(idempotencyKey: key)) {
            case .ok(let response): return try Conversation(response.body.json)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        }
        switch try await generated.getConversation(path: .init(id: id)) {
        case .ok(let response): return try Conversation(response.body.json)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func hideConversation(_ id: String) async throws {
        let key = UUID().uuidString
        switch try await generated.hideConversation(path: .init(id: id), headers: .init(idempotencyKey: key)) {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func source(_ id: String) async throws -> PostSource {
        switch try await generated.getStatusSource(path: .init(id: id)) {
        case .ok(let response):
            let source = try response.body.json
            guard source.article == nil else { throw TimelineLoadError.invalidAnswer }
            return PostSource(text: source.text, warning: source.spoilerText, language: source.language)
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }

    public func changePost(_ post: Post, action: PostAction) async throws -> PostPage {
        try await changePost(post, action: action, key: UUID().uuidString)
    }

    public func changePost(_ post: Post, action: PostAction, key: String) async throws -> PostPage {
        do {
            let id = post.id
            switch action {
            case .favourite:
                switch try await generated.favouriteStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unfavourite:
                switch try await generated.unfavouriteStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .bookmark:
                switch try await generated.bookmarkStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unbookmark:
                switch try await generated.unbookmarkStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .boost:
                switch try await generated.boostStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unboost:
                switch try await generated.unboostStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .pin:
                switch try await generated.pinStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unpin:
                switch try await generated.unpinStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .muteThread:
                switch try await generated.muteStatusThread(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unmuteThread:
                switch try await generated.unmuteStatusThread(path: .init(id: id), headers: .init(idempotencyKey: key))
                {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .react(let emoji):
                switch try await generated.reactToStatus(
                    path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(.init(emoji: emoji)))
                {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .unreact:
                switch try await generated.unreactToStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .policy(let kind, let rule):
                let request = try Self.policyChange(kind, rule)
                switch try await generated.setStatusInteractionPolicy(
                    path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
                {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .vote(let poll, let choices):
                let request = Components.Schemas.VoteInPollRequest(pollId: poll, choices: choices)
                switch try await generated.voteInPoll(
                    path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
                {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            case .edit(let source):
                // editStatus replaces attachments too. Do not silently drop files absent from a partial response.
                guard post.omittedMediaCount == 0, post.poll == nil else { throw TimelineLoadError.invalidAnswer }
                let attachments = post.media.map {
                    Components.Schemas.StatusMediaItem(id: $0.id, description: $0.description)
                }
                // Without a language the server would give the post the account's default.
                let request = Components.Schemas.EditStatusRequest(
                    text: source.text, spoilerText: source.warning, sensitive: post.isSensitive,
                    language: LanguageNames.chosen(source.language) ?? LanguageNames.undetermined, media: attachments)
                switch try await generated.editStatus(
                    path: .init(id: id), headers: .init(idempotencyKey: key), body: .json(request))
                {
                case .ok(let response): return PostPage(status: try response.body.json)
                case .default(let status, let problem): throw Self.timelineError(status: status, problem)
                }
            }
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    public func deletePost(_ id: String) async throws {
        let key = UUID().uuidString
        switch try await generated.deleteStatus(path: .init(id: id), headers: .init(idempotencyKey: key)) {
        case .noContent: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        }
    }
}

extension SocialPage {
    init(_ page: PostPage) {
        self.init(entries: page.items.map(SocialEntry.post), nextCursor: page.nextCursor, records: page)
    }

    fileprivate init(_ page: Components.Schemas.AccountPage) {
        self.init(entries: page.value2.items.map { .account(Account($0)) }, nextCursor: page.value1.nextCursor)
    }
}

extension AccountProfile {
    init(_ value: Components.Schemas.CredentialAccount) {
        self.init(value.value1, sourceBio: value.value2.source.note)
        editor = ProfileDraft(value)
        details.posts = value.value2.statusesCount
        details.requests = value.value2.followRequestsCount
    }

    fileprivate init(_ value: Components.Schemas.Account, sourceBio: String? = nil) {
        let emojis = value.emojis.compactMap { CustomEmoji($0) }
        self.init(
            account: Account(value), bio: PostContentParser.blocks(html: value.note, emojis: emojis),
            followers: value.followersCount, following: value.followingCount, locked: value.locked,
            sourceName: value.displayName, sourceBio: sourceBio)
        details.header = value.header.flatMap { URL(string: $0.animated?.medium.url ?? $0.large.url) }
        details.joined = value.createdAt
        details.bot = value.bot
        details.badges = value.badges.map { $0.label }
        details.fields = value.fields.map {
            ProfileField(name: $0.name, value: PostContentParser.blocks(html: $0.value, emojis: emojis))
        }
        details.moved = value.moved.map { Account($0) }
        details.unavailable = value.unavailable == true
        details.room = value.voiceRoom.map {
            ProfileRoom(id: $0.id, name: $0.name, role: $0.role.rawValue, participants: $0.participantsCount)
        }
    }
}

extension Relationship {
    init(_ value: Components.Schemas.Relationship) {
        self.init(
            following: value.following == true, requested: value.requested == true,
            followsYou: value.followedBy == true, muting: value.muting == true, blocking: value.blocking == true,
            note: value.note ?? "", subscribed: value.notify == true)
        showBoosts = value.showBoosts ?? true
    }
}

extension Conversation {
    init(_ value: Components.Schemas.Conversation) throws {
        guard let item = PostPage(status: value.lastStatus.value1).items.first else {
            throw TimelineLoadError.invalidAnswer
        }
        self.init(id: value.id, accounts: value.accounts.map { Account($0) }, latest: item, unread: value.unread)
    }
}

// The settings of an account and what a server says of itself, as the types of Domain/AccountTools.swift.
import Domain
import Foundation
import GeneratedAPI

extension APIClient: AccountTools {
    /// What a settings request failed with. A refused value comes with the server's explanation of it.
    private static func failure(_ status: Int, _ answer: Components.Responses.Problem) -> TimelineLoadError {
        guard (400..<500).contains(status), status != 404, status != 429,
            case .applicationProblemJson(let problem) = answer.body
        else { return timelineError(status: status, answer) }
        return refusal(problem)
    }

    private static func refusal(_ problem: Components.Schemas.Problem) -> TimelineLoadError {
        let detail = problem.detail?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return .problem(title: detail.isEmpty ? problem.title : detail, status: problem.status)
    }

    /// Makes what the generated client throws one of the errors the screens tell apart.
    private func answer<Value: Sendable>(_ request: () async throws -> Value) async throws -> Value {
        do {
            return try await request()
        } catch let error as TimelineLoadError {
            throw error
        } catch {
            throw try Self.timelineError(error)
        }
    }

    private var idempotencyKey: String { UUID().uuidString }

    // MARK: Preferences

    public func preferences() async throws -> AccountPreferences {
        try await answer {
            switch try await generated.getPreferences() {
            case .ok(let response): return AccountPreferences(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func update(_ change: PreferenceChange) async throws -> AccountPreferences {
        let patch: Components.Schemas.UpdatePreferencesRequest
        switch change {
        case .locale(let tag?): patch = .init(locale: tag, localeFollowsBrowser: false)
        case .locale(nil): patch = .init(locale: Locale.preferredLanguages.first, localeFollowsBrowser: true)
        case .timeZone(let name?): patch = .init(timeZone: name, timeZoneFollowsBrowser: false)
        case .timeZone(nil): patch = .init(timeZone: TimeZone.current.identifier, timeZoneFollowsBrowser: true)
        case .visibility(let value): patch = .init(defaultVisibility: .init(rawValue: value.rawValue))
        case .postLanguage(let tag): patch = .init(defaultPostLanguage: tag)
        case .timelineLanguages(let tags): patch = .init(timelineLanguages: tags)
        case .requiresMediaDescription(let on): patch = .init(requireMediaDescription: on)
        case .autoInsert(let on): patch = .init(timelineAutoInsert: on)
        case .smallCards(let small): patch = .init(linkCardSize: small ? .small : .large)
        case .rule(let kind, let rule):
            guard let value = Components.Schemas.InteractionRule(rule) else { throw TimelineLoadError.invalidAnswer }
            let policy = Components.Schemas.InteractionPolicyChange(
                reply: kind == .reply ? value : nil, announce: kind == .announce ? .init(value1: value) : nil,
                quote: kind == .quote ? value : nil)
            patch = .init(defaultInteractionPolicy: .init(value1: policy))
        }
        return try await answer {
            switch try await generated.updatePreferences(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(patch))
            {
            case .ok(let response): return AccountPreferences(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    // MARK: Notifications

    public func notificationDelivery() async throws -> [NotificationDelivery] {
        try await answer {
            switch try await generated.getNotificationSettings() {
            case .ok(let response): return Self.delivery(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func deliver(_ kind: DeliveryKind, by channel: NotificationDelivery.Channel, enabled: Bool) async throws
        -> [NotificationDelivery]
    {
        guard let group = Components.Schemas.NotificationGroup(rawValue: kind.rawValue) else {
            throw TimelineLoadError.invalidAnswer
        }
        return try await answer {
            switch try await generated.updateNotificationSettings(
                headers: .init(idempotencyKey: idempotencyKey),
                body: .json(
                    .init(changes: [.init(group: group, channel: channel == .app ? .inApp : .email, enabled: enabled)]))
            ) {
            case .ok(let response): return Self.delivery(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    private static func delivery(_ settings: Components.Schemas.NotificationSettings) -> [NotificationDelivery] {
        func setting(_ cell: Components.Schemas.NotificationSettingCell) -> NotificationDelivery.Setting {
            .init(enabled: cell.enabled, fixed: cell.fixed)
        }
        return settings.rows.compactMap { row in
            DeliveryKind(rawValue: row.group.rawValue).map {
                NotificationDelivery(kind: $0, app: setting(row.inApp), email: row.email.map(setting))
            }
        }
    }

    public func notificationRules() async throws -> [NotificationSender: NotificationAction] {
        try await answer {
            switch try await generated.getNotificationPolicy() {
            case .ok(let response): return try Self.rules(response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func setRule(_ action: NotificationAction, for source: NotificationSender) async throws
        -> [NotificationSender: NotificationAction]
    {
        guard let value = Components.Schemas.NotificationPolicyAction(rawValue: action.rawValue) else {
            throw TimelineLoadError.invalidAnswer
        }
        let patch = Components.Schemas.NotificationPolicyUpdate(
            notFollowing: source == .notFollowing ? value : nil,
            notFollower: source == .notFollower ? value : nil,
            newAccount: source == .newAccount ? value : nil,
            unsolicitedPrivateMention: source == .privateMention ? value : nil,
            limitedAccount: source == .limitedAccount ? value : nil)
        return try await answer {
            switch try await generated.updateNotificationPolicy(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(patch))
            {
            case .ok(let response): return try Self.rules(response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    private static func rules(_ policy: Components.Schemas.NotificationPolicy) throws
        -> [NotificationSender: NotificationAction]
    {
        func action(_ value: Components.Schemas.NotificationPolicyAction) throws -> NotificationAction {
            guard let action = NotificationAction(rawValue: value.rawValue) else {
                throw TimelineLoadError.invalidAnswer
            }
            return action
        }
        return [
            .notFollowing: try action(policy.notFollowing), .notFollower: try action(policy.notFollower),
            .newAccount: try action(policy.newAccount),
            .privateMention: try action(policy.unsolicitedPrivateMention),
            .limitedAccount: try action(policy.limitedAccount),
        ]
    }

    // MARK: Profile and relationships

    public func featuredTags() async throws -> [String] {
        try await answer {
            switch try await generated.listFeaturedTags() {
            case .ok(let response): return try response.body.json.items.map(\.name)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func setFeaturedTags(_ names: [String]) async throws -> [String] {
        try await answer {
            switch try await generated.setFeaturedTags(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(.init(names: names)))
            {
            case .ok(let response): return try response.body.json.items.map(\.name)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func badges() async throws -> [ProfileBadge] {
        try await answer {
            switch try await generated.listBadgeChoices() {
            case .ok(let response): return try response.body.json.items.map(ProfileBadge.init)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func setBadge(_ id: String, displayed: Bool) async throws -> ProfileBadge {
        try await answer {
            switch try await generated.updateBadgeChoice(
                path: .init(roleId: id), headers: .init(idempotencyKey: idempotencyKey),
                body: .json(.init(displayed: displayed)))
            {
            case .ok(let response): return ProfileBadge(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func isListedAsSupporter() async throws -> Bool {
        try await answer {
            switch try await generated.getSupporterListing() {
            case .ok(let response): return try response.body.json.listed
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func setListedAsSupporter(_ listed: Bool) async throws -> Bool {
        try await answer {
            switch try await generated.updateSupporterListing(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(.init(listed: listed)))
            {
            case .ok(let response): return try response.body.json.listed
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func subscriptions(cursor: String?) async throws -> ItemsPage<Account> {
        try await answer {
            switch try await generated.listSubscriptions(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(page.value2.items.map { Account($0) }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func unsubscribe(from account: String) async throws {
        try await answer {
            switch try await generated.unsubscribeAccount(
                path: .init(id: account), headers: .init(idempotencyKey: idempotencyKey))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func mutedDomains(cursor: String?) async throws -> ItemsPage<MutedDomain> {
        try await answer {
            switch try await generated.listDomainMutes(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(page.value2.items.map(MutedDomain.init), cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func muteDomain(_ domain: String) async throws -> MutedDomain {
        try await answer {
            switch try await generated.muteDomain(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(.init(domain: domain)))
            {
            case .ok(let response): return MutedDomain(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func unmuteDomain(_ domain: String) async throws {
        try await answer {
            switch try await generated.unmuteDomain(
                path: .init(domain: domain), headers: .init(idempotencyKey: idempotencyKey))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func aliases() async throws -> [AccountAlias] {
        try await answer {
            switch try await generated.listAccountAliases() {
            case .ok(let response):
                return try response.body.json.items.map { alias in
                    AccountAlias(uri: alias.uri, handle: alias.acct.map { $0.hasPrefix("@") ? $0 : "@" + $0 })
                }
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func retention() async throws -> RetentionPolicy {
        try await answer {
            switch try await generated.getAutoDeletePolicy() {
            case .ok(let response): return RetentionPolicy(try response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    // MARK: Emoji

    public func emojiDirectory() async throws -> [ComposerEmoji] {
        try await answer { try await composerEmojis() }
    }

    public func ownEmojis(cursor: String?) async throws -> (quota: EmojiQuota, page: ItemsPage<OwnEmoji>) {
        try await answer {
            switch try await generated.listOwnCustomEmojis(query: .init(cursor: cursor)) {
            case .ok(let response):
                let answer = try response.body.json
                let page = answer.value2
                return (
                    EmojiQuota(used: page.used, pending: page.pending, limit: page.limit, resetsAt: page.resetsAt),
                    ItemsPage(page.items.map(OwnEmoji.init), cursor: answer.value1.nextCursor)
                )
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func updateEmoji(_ id: String, _ change: OwnEmojiChange) async throws -> OwnEmoji {
        let patch: Components.Schemas.UpdateOwnCustomEmojiRequest
        switch change {
        case .visibleInPicker(let visible): patch = .init(visibleInPicker: visible)
        case .names(let category, let aliases): patch = .init(category: category, aliases: aliases)
        }
        return try await answer {
            switch try await generated.updateOwnCustomEmoji(
                path: .init(id: id), headers: .init(idempotencyKey: idempotencyKey), body: .json(patch))
            {
            case .ok(let response): return OwnEmoji(try response.body.json)
            case .unprocessableContent(let problem):
                throw Self.refusal(try problem.body.applicationProblemJson.value1)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func deleteEmoji(_ id: String) async throws {
        try await answer {
            switch try await generated.deleteOwnCustomEmoji(
                path: .init(id: id), headers: .init(idempotencyKey: idempotencyKey))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func emojiRequests(cursor: String?) async throws -> ItemsPage<EmojiRequest> {
        try await answer {
            switch try await generated.listCustomEmojiRequests(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(
                    // A request in a state that this version does not know is left out, not the page.
                    page.value2.items.compactMap { try? EmojiRequest($0) }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func withdrawEmojiRequest(_ id: String) async throws -> EmojiRequest {
        try await answer {
            switch try await generated.withdrawCustomEmojiRequest(
                path: .init(id: id), headers: .init(idempotencyKey: idempotencyKey))
            {
            case .ok(let response): return try EmojiRequest(response.body.json)
            case .conflict(let problem): throw Self.refusal(try problem.body.applicationProblemJson.value1)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func emojiImageLimit() async throws -> Int64? {
        try await answer {
            switch try await generated.getInstance() {
            case .ok(let response): return try response.body.json.limits.maxCustomEmojiBytes
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func submitEmoji(_ request: EmojiSubmission, data: Data, mime: String) async throws -> EmojiRequest {
        try await answer {
            let media = try await uploadAccountImage(data, mime: mime, purpose: "emoji")
            let body = Components.Schemas.NewCustomEmojiRequest(
                kind: request.replacing == nil ? .create : .image,
                shortcode: request.replacing == nil ? request.shortcode : nil,
                emojiId: request.replacing.map { .init(value1: $0) }, mediaId: media)
            switch try await generated.createCustomEmojiRequest(
                headers: .init(idempotencyKey: idempotencyKey), body: .json(body))
            {
            case .created(let response): return try EmojiRequest(response.body.json)
            case .unprocessableContent(let problem):
                throw Self.refusal(try problem.body.applicationProblemJson.value1)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    // MARK: Supporting the server

    public func supporterStatus() async throws -> SupporterStatus {
        try await answer {
            switch try await generated.getOwnSupporterSubscription() {
            case .ok(let response): return try SupporterStatus(response.body.json)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func supporters(cursor: String?) async throws -> ItemsPage<Account> {
        try await answer {
            switch try await generated.listInstanceSupporters(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(page.value2.items.map { Account($0.account) }, cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func domainRestrictions(cursor: String?) async throws -> ItemsPage<DomainRestriction> {
        try await answer {
            switch try await generated.listInstanceDomainActions(query: .init(cursor: cursor)) {
            case .ok(let response):
                let page = try response.body.json
                return ItemsPage(page.value2.items.map(DomainRestriction.init), cursor: page.value1.nextCursor)
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }

    public func serverProfile() async throws -> ServerProfile {
        try await answer {
            switch try await generated.getInstance() {
            case .ok(let response):
                var server = ServerProfile(try response.body.json)
                if case .ok(let summary) = try? await generated.getInstanceOverview(),
                    let counts = try? summary.body.json.counts
                {
                    server.members = counts.members
                    server.startedAt = counts.startedAt
                }
                return server
            case .default(let status, let problem): throw Self.failure(status, problem)
            }
        }
    }
}

// MARK: The generated types

extension AccountPreferences {
    init(_ value: Components.Schemas.Preferences) {
        let policy = value.defaultInteractionPolicy.value1
        self.init(
            locale: value.localeFollowsBrowser ? nil : value.locale,
            timeZone: value.timeZoneFollowsBrowser ? nil : value.timeZone,
            visibility: PostVisibility(rawValue: value.defaultVisibility.rawValue) ?? .private,
            postLanguage: value.defaultPostLanguage, timelineLanguages: value.timelineLanguages,
            requiresMediaDescription: value.requireMediaDescription, autoInsert: value.timelineAutoInsert,
            smallCards: value.linkCardSize.value1 == .small,
            rules: [
                .reply: PostRule(policy.reply), .announce: PostRule(policy.announce.value1),
                .quote: PostRule(policy.quote),
            ])
    }
}

extension PostRule {
    /// An audience this app does not know lets nobody else in.
    init(_ rule: Components.Schemas.InteractionRule) {
        self.init(
            automatic: Audience(rawValue: rule.automatic.rawValue) ?? .nobody,
            manual: rule.manual.flatMap { Audience(rawValue: $0.value1.rawValue) })
    }
}

extension Components.Schemas.InteractionRule {
    init?(_ rule: PostRule) {
        guard let automatic = Components.Schemas.InteractionAudience(rawValue: rule.automatic.rawValue) else {
            return nil
        }
        let manual = rule.manual.flatMap { Components.Schemas.InteractionAudience(rawValue: $0.rawValue) }
        self.init(automatic: automatic, manual: manual.map { .init(value1: $0) })
    }
}

extension ProfileBadge {
    init(_ badge: Components.Schemas.BadgeChoice) {
        self.init(id: badge.roleId, label: badge.label, displayed: badge.displayed)
    }
}

extension MutedDomain {
    init(_ mute: Components.Schemas.DomainMute) {
        self.init(domain: mute.domain, mutedAt: mute.createdAt)
    }
}

extension RetentionPolicy {
    init(_ settings: Components.Schemas.AutoDeleteSettings) {
        let limit = settings.value2.serverLimit
        let rule = limit?.value2.effective ?? settings.value1
        let exceptions: [(Bool, Exception)] = [
            (rule.keepPinned, .pinned), (rule.keepBookmarked, .bookmarked), (rule.keepFavourited, .favourites),
            (rule.keepMedia, .media), (rule.keepPolls, .polls), (rule.keepArticles == true, .articles),
        ]
        let visibilities = rule.keepVisibilities.compactMap { PostVisibility(rawValue: $0.rawValue) }
        self.init(
            days: rule.enabled ? rule.minAgeDays : nil,
            keeps: exceptions.filter(\.0).map(\.1) + visibilities.map(Exception.visibility),
            keepsBoosts: rule.keepMinBoosts, keepsFavourites: rule.keepMinFavourites,
            serverDays: limit?.value1.maxAgeDays, serverStart: limit?.value2.enforceFrom)
    }
}

extension OwnEmoji {
    init(_ emoji: Components.Schemas.OwnCustomEmoji) {
        self.init(
            id: emoji.id, shortcode: emoji.shortcode, image: ServerProfile.webURL(emoji.url),
            enabled: emoji.state == .enabled, visibleInPicker: emoji.visibleInPicker,
            category: emoji.category ?? "", aliases: emoji.aliases)
    }
}

extension EmojiRequest {
    init(_ request: Components.Schemas.CustomEmojiRequest) throws {
        guard let state = State(rawValue: request.state.rawValue) else { throw TimelineLoadError.invalidAnswer }
        self.init(
            id: request.id, shortcode: request.shortcode, image: ServerProfile.webURL(request.url),
            replacesImage: request.kind == .image, state: state, reason: request.reason, createdAt: request.createdAt)
    }
}

extension Price {
    init(_ money: Components.Schemas.Money) throws {
        guard let amount = Decimal(string: money.amount, locale: Locale(identifier: "en_US_POSIX")) else {
            throw TimelineLoadError.invalidAnswer
        }
        self.init(amount: amount, currency: money.currency)
    }
}

extension SupporterStatus {
    init(_ own: Components.Schemas.OwnSupporterSubscription) throws {
        guard let item = own.subscription else {
            self = .none(own.ineligibleReason.flatMap { Ineligibility(rawValue: $0.rawValue) })
            return
        }
        guard let state = SupporterMembership.State(rawValue: item.state.rawValue),
            let interval = BillingInterval(rawValue: item.interval.rawValue)
        else { throw TimelineLoadError.invalidAnswer }
        let change = try item.scheduledChange.map { next in
            SupporterMembership.Change(
                planName: next.planName, price: try Price(next.price),
                interval: BillingInterval(rawValue: next.interval.rawValue) ?? interval, date: next.effectiveAt)
        }
        self = .member(
            SupporterMembership(
                planName: item.planName, state: state, price: try Price(item.price), interval: interval,
                startedAt: item.startedAt, periodEndsAt: item.periodEndsAt, graceEndsAt: item.graceEndsAt,
                endReason: item.endReason.flatMap { SupporterMembership.EndReason(rawValue: $0.rawValue) },
                scheduledChange: change))
    }
}

extension DomainRestriction {
    init(_ action: Components.Schemas.InstanceDomainAction) {
        self.init(
            id: action.digest, domain: action.domain, kind: action.kind == .limit ? .limit : .suspend,
            comment: action.comment)
    }
}

extension ServerProfile {
    init(_ instance: Components.Schemas.Instance) {
        self.init(name: instance.name, domain: instance.domain, version: instance.version)
        let text = instance.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        introduction = text?.isEmpty == false ? text : instance.shortDescription
        image = Self.webURL(instance.thumbnail?.url)
        imageAlt = instance.thumbnail?.alt
        if let end = instance.closure { closure = (end.message, end.closesAt, end.exportUntil) }
        rules = instance.rules.map { (text: $0.text, hint: $0.hint) }
        contact = instance.contact?.account?.value1.acct
        email = instance.contact?.email
        terms = Self.webURL(instance.termsUrl)
        privacy = Self.webURL(instance.privacyPolicyUrl)
        commerce = Self.webURL(instance.commerceDisclosureUrl)
        status = Self.webURL(instance.statusPageUrl)
        source = Self.webURL(instance.sourceUrl)
    }
}

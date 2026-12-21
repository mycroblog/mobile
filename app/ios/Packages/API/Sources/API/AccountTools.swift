import Domain
import Foundation
import GeneratedAPI

extension APIClient: AccountTools {
    public func page(_ section: AccountSection, cursor: String?) async throws -> AccountToolPage {
        let calendar = Calendar(identifier: .gregorian)
        let today = Date.now
        let start = calendar.date(byAdding: .month, value: -11, to: today) ?? today
        let from = String(start.ISO8601Format().prefix(7)) + "-01"
        let to = String(today.ISO8601Format().prefix(10))
        switch section {
        case .publishing:
            switch try await generated.getPreferences() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage([
                    .init(
                        "Default visibility", value.defaultVisibility.rawValue, "visibility", [.choose],
                        choices: ["public", "local", "unlisted", "private", "direct"]),
                    .init("Post language", value.defaultPostLanguage, "language", [.edit]),
                    .init(
                        "Timeline languages (comma-separated)", value.timelineLanguages.joined(separator: ", "),
                        "languages", [.edit]),
                    option("Require media descriptions", "alt", value.requireMediaDescription),
                    option("Show new posts automatically", "insert", value.timelineAutoInsert),
                    .init(
                        "Link previews", value.linkCardSize.value1.rawValue, "cards", [.choose],
                        choices: ["large", "small"]),
                    .init("Time zone", value.timeZone, "zone", [.edit]),
                    .init("Server language", value.locale, "locale", [.edit]),
                ])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .delivery:
            switch try await generated.getNotificationSettings() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.rows.flatMap { row in
                        func item(_ channel: String, _ cell: Components.Schemas.NotificationSettingCell) -> AccountItem
                        {
                            let title = (row.group.rawValue + " · " + channel).replacingOccurrences(of: "_", with: " ")
                            return AccountItem(
                                title, cell.enabled ? "On" : "Off", row.group.rawValue + "/" + channel,
                                cell.fixed ? [] : [cell.enabled ? .disable : .enable])
                        }
                        return [item("in_app", row.inApp), row.email.map { item("email", $0) }].compactMap { $0 }
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .requests:
            switch try await generated.getNotificationPolicy() {
            case .ok(let response):
                let value = try response.body.json
                func rule(_ title: String, _ key: String, _ action: Components.Schemas.NotificationPolicyAction)
                    -> AccountItem
                {
                    .init(title, action.rawValue, key, [.choose], choices: ["accept", "filter", "drop"])
                }
                return AccountToolPage([
                    rule("People I do not follow", "following", value.notFollowing),
                    rule("People who do not follow me", "follower", value.notFollower),
                    rule("New accounts", "new", value.newAccount),
                    rule("Unsolicited private mentions", "private", value.unsolicitedPrivateMention),
                    rule("Limited accounts", "limited", value.limitedAccount),
                ])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .tags:
            switch try await generated.listFeaturedTags() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage([
                    .init("Hashtags (comma-separated)", value.items.map(\.name).joined(separator: ", "), "", [.edit])
                ])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .badges:
            switch try await generated.listBadgeChoices() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init($0.label, "", $0.roleId, [$0.displayed ? .hide : .display])
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .subscriptions:
            switch try await generated.listSubscriptions(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init("@" + $0.acct, $0.displayName, $0.id, [.unsubscribe])
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .domains:
            switch try await generated.listDomainMutes(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init($0.domain, "", $0.domain, [.unmute])
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .aliases:
            switch try await generated.listAccountAliases() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init($0.acct ?? "", $0.uri, $0.uri, [.remove])
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .sessions:
            switch try await generated.listSessions() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init(
                            $0.userAgent ?? "",
                            [$0.ip, $0.signedInAt.formatted()].compactMap { $0 }.joined(separator: " · "), $0.id,
                            [.revoke])
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .apps:
            switch try await generated.listAuthorizedApps() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init($0.name, $0.scope, $0.id, [.revoke])
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .invites:
            switch try await generated.listOwnInvites(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                var items: [AccountItem] = []
                if cursor == nil, value.value2.canCreate { items.append(.init("Invitation", "", "", [.create])) }
                for link in value.value2.items {
                    let detail = "\(link.state.rawValue) · \(link.uses)/\(link.maxUses) · \(link.expiresAt.formatted())"
                    items.append(.init(link.url, detail, link.id, link.state == .usable ? [.revoke] : []))
                }
                return AccountToolPage(items, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .emojis:
            switch try await generated.listOwnCustomEmojis(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init(
                            ":" + $0.shortcode + ":", $0.state.rawValue, $0.id,
                            [$0.visibleInPicker ? .hide : .display, .delete])
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .emojiRequests:
            switch try await generated.listCustomEmojiRequests(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init(
                            ":" + $0.shortcode + ":",
                            [$0.state.rawValue, $0.reason].compactMap { $0 }.joined(separator: " · "), $0.id,
                            $0.state == .pending ? [.withdraw] : [])
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .directory:
            switch try await generated.listCustomEmojis() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init(
                            ":" + $0.shortcode + ":",
                            [$0.category, $0.aliases.joined(separator: ", ")].compactMap { $0 }.joined(separator: " "))
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .tips:
            switch try await generated.getInstanceTipAmounts() {
            case .ok(let response):
                return AccountToolPage(try response.body.json.amounts.map { AccountItem(price($0)) })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .plans:
            switch try await generated.listSupporterPlans() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.items.map {
                        .init(
                            $0.name,
                            "\($0.description)\n\(price($0.monthlyPrice)) / month · \(price($0.yearlyPrice)) / year")
                    })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .supporters:
            switch try await generated.listInstanceSupporters(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init("@" + $0.account.acct, $0.account.displayName)
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .membership:
            switch try await generated.getOwnSupporterSubscription() {
            case .ok(let response):
                let value = try response.body.json
                guard let item = value.subscription else { return AccountToolPage([]) }
                return AccountToolPage([
                    .init(item.planName, "\(item.state.rawValue) · \(price(item.price)) / \(item.interval.rawValue)")
                ])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .listing:
            switch try await generated.getSupporterListing() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage([option("Show me in the supporter list", "listed", value.listed)])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .costs:
            switch try await generated.getInstanceCostTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.periods.map { .init($0.label, $0.totals.map(price).joined(separator: ", ")) })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .income:
            switch try await generated.getInstanceIncomeTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(value.periods.map { .init($0.label, $0.net.map(price).joined(separator: ", ")) })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .rates:
            switch try await generated.getInstanceExchangeRates() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.rates.map { .init("\($0.from) → \($0.to)", "\($0.rate) · \($0.effectiveOn.value1)") })
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .restrictions:
            switch try await generated.listInstanceDomainActions(query: .init(cursor: cursor)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.value2.items.map {
                        .init($0.domain, [$0.kind.rawValue, $0.comment].compactMap { $0 }.joined(separator: " · "))
                    }, cursor: value.value1.nextCursor)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }

        }
    }

    private func price(_ amount: Components.Schemas.Money) -> String { amount.amount + " " + amount.currency }

    private func option(_ title: String, _ key: String, _ on: Bool) -> AccountItem {
        .init(title, on ? "On" : "Off", key, [on ? .disable : .enable])
    }

    public func apply(_ section: AccountSection, target: String, action: AccountButton, input: String) async throws {
        let key = UUID().uuidString
        let enabled = action == .enable || action == .display
        let fields = input.split(separator: ",").map {
            $0.trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "#")))
        }.filter { !$0.isEmpty }
        switch (section, action) {
        case (.publishing, _):
            let patch: Components.Schemas.UpdatePreferencesRequest
            switch target {
            case "language": patch = .init(defaultPostLanguage: input)
            case "languages": patch = .init(timelineLanguages: fields)
            case "alt": patch = .init(requireMediaDescription: enabled)
            case "insert": patch = .init(timelineAutoInsert: enabled)
            case "zone": patch = .init(timeZone: input, timeZoneFollowsBrowser: false)
            case "locale": patch = .init(locale: input, localeFollowsBrowser: false)
            case "cards": patch = .init(linkCardSize: .init(rawValue: input))
            case "visibility": patch = .init(defaultVisibility: .init(rawValue: input))
            default: throw TimelineLoadError.invalidAnswer
            }
            switch try await generated.updatePreferences(headers: .init(idempotencyKey: key), body: .json(patch)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.delivery, _):
            guard let group = Components.Schemas.NotificationGroup(rawValue: String(target.prefix { $0 != "/" })) else {
                throw TimelineLoadError.invalidAnswer
            }
            switch try await generated.updateNotificationSettings(
                headers: .init(idempotencyKey: key),
                body: .json(
                    .init(changes: [
                        .init(group: group, channel: target.hasSuffix("/email") ? .email : .inApp, enabled: enabled)
                    ])))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.requests, _):
            guard let rule = Components.Schemas.NotificationPolicyAction(rawValue: input) else {
                throw TimelineLoadError.invalidAnswer
            }
            let patch = Components.Schemas.NotificationPolicyUpdate(
                notFollowing: target == "following" ? rule : nil,
                notFollower: target == "follower" ? rule : nil,
                newAccount: target == "new" ? rule : nil,
                unsolicitedPrivateMention: target == "private" ? rule : nil,
                limitedAccount: target == "limited" ? rule : nil)
            switch try await generated.updateNotificationPolicy(headers: .init(idempotencyKey: key), body: .json(patch))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.tags, _):
            switch try await generated.setFeaturedTags(
                headers: .init(idempotencyKey: key), body: .json(.init(names: fields)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.badges, _):
            switch try await generated.updateBadgeChoice(
                path: .init(roleId: target), headers: .init(idempotencyKey: key), body: .json(.init(displayed: enabled))
            ) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.listing, _):
            switch try await generated.updateSupporterListing(
                headers: .init(idempotencyKey: key), body: .json(.init(listed: enabled)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.subscriptions, .unsubscribe):
            switch try await generated.unsubscribeAccount(path: .init(id: target), headers: .init(idempotencyKey: key))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.domains, .mute):
            switch try await generated.muteDomain(
                headers: .init(idempotencyKey: key), body: .json(.init(domain: input)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.domains, .unmute):
            switch try await generated.unmuteDomain(path: .init(domain: target), headers: .init(idempotencyKey: key)) {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.aliases, .alias):
            switch try await generated.addAccountAlias(
                headers: .init(idempotencyKey: key), body: .json(.init(acct: input)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.aliases, .remove):
            switch try await generated.removeAccountAlias(
                query: .init(uri: target), headers: .init(idempotencyKey: key))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.sessions, .revoke):
            switch try await generated.revokeSession(path: .init(id: target), headers: .init(idempotencyKey: key)) {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.apps, .revoke):
            switch try await generated.revokeAuthorizedApp(path: .init(id: target), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.invites, .create):
            switch try await generated.createOwnInvite(headers: .init(idempotencyKey: key), body: .json(.init())) {
            case .created: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            case .forbidden: throw TimelineLoadError.problem(title: "Invitations unavailable", status: 403)
            }
        case (.invites, .revoke):
            switch try await generated.revokeOwnInvite(path: .init(id: target), headers: .init(idempotencyKey: key)) {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.emojis, .delete):
            switch try await generated.deleteOwnCustomEmoji(
                path: .init(id: target), headers: .init(idempotencyKey: key))
            {
            case .noContent: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case (.emojis, _):
            switch try await generated.updateOwnCustomEmoji(
                path: .init(id: target), headers: .init(idempotencyKey: key),
                body: .json(.init(visibleInPicker: enabled)))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            case .unprocessableContent: throw TimelineLoadError.invalidAnswer
            }
        case (.emojiRequests, .withdraw):
            switch try await generated.withdrawCustomEmojiRequest(
                path: .init(id: target), headers: .init(idempotencyKey: key))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            case .conflict: throw TimelineLoadError.invalidAnswer
            }
        default: throw TimelineLoadError.invalidAnswer
        }
    }
}

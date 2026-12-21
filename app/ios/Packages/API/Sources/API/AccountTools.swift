import Domain
import Foundation
import GeneratedAPI

extension APIClient: AccountTools {
    public func page(_ section: AccountSection, cursor: String?) async throws -> AccountToolPage {
        let now = Date.now.ISO8601Format()
        let year = cursor.flatMap(Int.init) ?? Int(now.prefix(4)) ?? 1970
        let from = "\(year)-01-01"
        let to = min(String(now.prefix(10)), "\(year)-12-31")
        let older = year > 1970 ? String(year - 1) : nil
        switch section {
        case .retention:
            switch try await generated.getAutoDeletePolicy() {
            case .ok(let response):
                let settings = try response.body.json
                let limit = settings.value2.serverLimit
                let rule = limit?.value2.effective ?? settings.value1
                var rows = [
                    AccountItem("Automatic deletion", rule.enabled ? "After \(rule.minAgeDays) days" : "Disabled")
                ]
                if let limit {
                    rows.append(.init("Server maximum", "\(limit.value1.maxAgeDays) days"))
                    if let date = limit.value2.enforceFrom { rows.append(.init("Effective", date.formatted())) }
                }
                let exceptions: [(Bool, String)] = [
                    (rule.keepPinned, "Pinned"), (rule.keepBookmarked, "Bookmarked"),
                    (rule.keepFavourited, "Favourites"), (rule.keepMedia, "Media"), (rule.keepPolls, "Polls"),
                    (rule.keepArticles == true, "Articles"),
                ]
                let keep = exceptions.filter { $0.0 }.map { $0.1 } + rule.keepVisibilities.map { $0.rawValue }
                if !keep.isEmpty { rows.append(.init("Keep", keep.joined(separator: ", "))) }
                if rule.keepMinBoosts > 0 {
                    rows.append(.init("Keep from this many boosts", String(rule.keepMinBoosts)))
                }
                if rule.keepMinFavourites > 0 {
                    rows.append(.init("Keep from this many favourites", String(rule.keepMinFavourites)))
                }
                return AccountToolPage(rows)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .publishing:
            switch try await generated.getPreferences() {
            case .ok(let response):
                let value = try response.body.json
                let policy = value.defaultInteractionPolicy.value1
                func rule(_ title: String, _ target: String, _ value: Components.Schemas.InteractionRule) -> AccountItem
                {
                    let audiences = ["nobody", "mentioned", "followers", "everyone"]
                    let choices = audiences.enumerated().flatMap { index, name in
                        [name] + audiences.dropFirst(index + 1).map { name + " · approve " + $0 }
                    }
                    let label =
                        value.automatic.rawValue + (value.manual.map { " · approve " + $0.value1.rawValue } ?? "")
                    return AccountItem(title, label, target, [.choose], choices: choices)
                }
                return AccountToolPage(
                    [
                        rule("Replies", "reply", policy.reply),
                        rule("Boosts", "announce", policy.announce.value1),
                        rule("Quotes", "quote", policy.quote),
                        .init(
                            "Default visibility", value.defaultVisibility.rawValue, "visibility", [.choose],
                            choices: ["public", "local", "unlisted", "private"]),
                        .init("Post language", value.defaultPostLanguage, "language", [.edit]),
                        .init(
                            "Timeline languages (comma-separated)", value.timelineLanguages.joined(separator: ", "),
                            "languages", [.edit]),
                        option("Require media descriptions", "alt", value.requireMediaDescription),
                        option("Show new posts automatically", "insert", value.timelineAutoInsert),
                        .init(
                            "Link previews", value.linkCardSize.value1.rawValue, "cards", [.choose],
                            choices: ["large", "small"]),
                        .init(
                            "Time zone (empty for device)", value.timeZoneFollowsBrowser ? "" : value.timeZone, "zone",
                            [.edit]),
                        .init(
                            "Display language (empty for device)", value.localeFollowsBrowser ? "" : value.locale,
                            "locale", [.edit]),
                    ],
                    options: DisplayOptions(
                        language: value.localeFollowsBrowser ? nil : value.locale,
                        zone: value.timeZoneFollowsBrowser ? nil : value.timeZone,
                        autoInsert: value.timelineAutoInsert, smallCards: value.linkCardSize.value1.rawValue == "small",
                        languages: value.timelineLanguages))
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
                        .init($0.acct ?? "", $0.uri, $0.uri)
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
                let page = value.value2
                var rows = [AccountItem]()
                if cursor == nil {
                    let limit = page.limit.map { String($0) } ?? "Unlimited"
                    rows.append(
                        .init(
                            "Monthly usage",
                            "\(page.used) / \(limit) · \(page.pending) pending · Resets \(page.resetsAt.formatted())"))
                    if page.limit.map({ page.used < $0 }) ?? true {
                        rows.append(.init("New custom emoji", "", "", [.requestEmoji]))
                    }
                }
                for item in page.items {
                    let code = ":" + item.shortcode + ":"
                    rows.append(
                        .init(
                            code, item.state.rawValue, item.id,
                            [item.visibleInPicker ? .hide : .display, .replaceImage, .delete]))
                    rows.append(.init(code + " category", item.category ?? "", "category/" + item.id, [.edit]))
                    rows.append(
                        .init(code + " aliases", item.aliases.joined(separator: ", "), "aliases/" + item.id, [.edit]))
                }
                return AccountToolPage(rows, cursor: value.value1.nextCursor)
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
                            [$0.createdAt.formatted(), $0.state.rawValue, $0.reason].compactMap { $0 }.joined(
                                separator: " · "), $0.id,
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
                guard let item = value.subscription else {
                    return AccountToolPage([
                        .init(
                            "No subscription",
                            value.ineligibleReason?.rawValue.replacingOccurrences(of: "_", with: " ") ?? "")
                    ])
                }
                var lines = [
                    "\(item.state.rawValue) · \(price(item.price)) / \(item.interval.rawValue)",
                    "Started \(item.startedAt.formatted())",
                ]
                if let date = item.periodEndsAt { lines.append("Period ends \(date.formatted())") }
                if let date = item.graceEndsAt { lines.append("Grace period ends \(date.formatted())") }
                if let reason = item.endReason {
                    lines.append(reason.rawValue.replacingOccurrences(of: "_", with: " "))
                }
                if let next = item.scheduledChange {
                    lines.append(
                        "\(next.effectiveAt.formatted()) · \(next.planName) · \(price(next.price)) / \(next.interval.rawValue)"
                    )
                }
                return AccountToolPage([.init(item.planName, lines.joined(separator: "\n"))])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .listing:
            switch try await generated.getSupporterListing() {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage([option("Show me in the supporter list", "listed", value.listed)])
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .about:
            switch try await generated.getInstance() {
            case .ok(let response):
                let value = try response.body.json
                var server = ServerProfile(name: value.name, domain: value.domain, version: value.version)
                let introduction = value.description?.trimmingCharacters(in: .whitespacesAndNewlines)
                server.introduction = introduction?.isEmpty == false ? introduction : value.shortDescription
                server.image = ServerProfile.webURL(value.thumbnail?.url)
                server.imageAlt = value.thumbnail?.alt
                if let closure = value.closure {
                    server.closure = (closure.message, closure.closesAt, closure.exportUntil)
                }
                server.rules = value.rules.map { (text: $0.text, hint: $0.hint) }
                server.contact = value.contact?.account?.value1.acct
                server.email = value.contact?.email
                if case .ok(let summary) = try? await generated.getInstanceOverview(),
                    let counts = try? summary.body.json.counts
                {
                    server.members = counts.members
                    server.startedAt = counts.startedAt
                }
                server.terms = ServerProfile.webURL(value.termsUrl)
                server.privacy = ServerProfile.webURL(value.privacyPolicyUrl)
                server.commerce = ServerProfile.webURL(value.commerceDisclosureUrl)
                server.status = ServerProfile.webURL(value.statusPageUrl)
                server.source = ServerProfile.webURL(value.sourceUrl)
                return AccountToolPage([], about: server)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .costs:
            switch try await generated.getInstanceCostTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response):
                let value = try response.body.json
                return AccountToolPage(
                    value.periods.reversed().map {
                        cost($0.label, $0.totals, $0.estimated, $0.converted, $0.breakdown)
                    }, cursor: older)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .income:
            switch try await generated.getInstanceIncomeTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response):
                return AccountToolPage(income(try response.body.json, current: cursor == nil), cursor: older)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
        case .finance:
            var rows = [AccountItem]()
            switch try await generated.getFinanceCostTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response):
                for period in try response.body.json.periods.reversed() {
                    let detail = period.items.map { item in
                        [item.provider, item.name, item.memo, price(item.amount)].compactMap { $0 }.joined(
                            separator: " · ")
                    }
                    rows.append(
                        cost(period.label, period.totals, period.estimated, period.converted, period.breakdown, detail))
                }
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
            switch try await generated.getFinanceIncomeTotals(query: .init(granularity: .month, from: from, to: to)) {
            case .ok(let response): rows += income(try response.body.json, current: cursor == nil)
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            }
            if cursor == nil, case .ok(let response) = try await generated.getFinanceExchangeRates() {
                rows += rates(try response.body.json)
            }
            return AccountToolPage(rows, cursor: older)
        case .rates:
            switch try await generated.getInstanceExchangeRates() {
            case .ok(let response): return AccountToolPage(rates(try response.body.json))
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

    public func submitEmoji(_ request: EmojiSubmission, data: Data, mime: String) async throws {
        let media = try await uploadAccountImage(data, mime: mime, purpose: "emoji")
        let body = Components.Schemas.NewCustomEmojiRequest(
            kind: request.replacing == nil ? .create : .image,
            shortcode: request.replacing == nil ? request.shortcode : nil,
            emojiId: request.replacing.map { .init(value1: $0) }, mediaId: media)
        switch try await generated.createCustomEmojiRequest(
            headers: .init(idempotencyKey: UUID().uuidString), body: .json(body))
        {
        case .created: return
        case .default(let status, let problem): throw Self.timelineError(status: status, problem)
        case .unprocessableContent: throw TimelineLoadError.invalidAnswer
        }
    }

    private func amounts(_ values: [Components.Schemas.Money], _ conversion: Components.Schemas.ConvertedMoney?)
        -> String
    {
        let original = values.map(price).joined(separator: ", ")
        guard let conversion else { return original }
        return (["≈ " + price(conversion.amount)] + conversion.unconverted.map(price)).joined(separator: " + ") + " ("
            + original + ")"
    }

    private func cost(
        _ month: String, _ totals: [Components.Schemas.Money], _ estimate: Bool,
        _ converted: Components.Schemas.ConvertedMoney?, _ breakdown: [Components.Schemas.CostBreakdownLine],
        _ detail: [String] = []
    ) -> AccountItem {
        var lines = [amounts(totals, converted)]
        lines += breakdown.map {
            $0.category.rawValue + " · " + $0.provider + " · " + amounts([$0.amount], $0.converted)
        }
        return .init(month + (estimate ? " · Estimated costs" : " · Costs"), (lines + detail).joined(separator: "\n"))
    }

    private func income(_ data: Components.Schemas.IncomeTotals, current: Bool) -> [AccountItem] {
        var rows = [AccountItem]()
        if current {
            for plan in data.plans ?? [] { rows.append(.init(plan.name, "Members · \(plan.members)")) }
            if data.tips == true { rows.append(.init("Includes tips")) }
        }
        for period in data.periods.reversed() {
            var line = amounts(period.net, period.netConverted)
            if let balance = period.balance { line += "\nBalance · " + amounts(balance, period.balanceConverted) }
            rows.append(.init(period.label + " · Income", line))
        }
        return rows
    }

    private func rates(_ rates: Components.Schemas.ExchangeRatesInUse) -> [AccountItem] {
        rates.rates.map {
            .init(
                "\($0.from) → \($0.to)",
                "\($0.rate) · \($0.effectiveOn.value1) · " + ($0.providerName ?? $0.source.value1.rawValue))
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
            case "reply", "announce", "quote":
                let parts = input.components(separatedBy: " · approve ")
                guard let automatic = Components.Schemas.InteractionAudience(rawValue: parts[0]) else {
                    throw TimelineLoadError.invalidAnswer
                }
                let manual = parts.dropFirst().first.flatMap(Components.Schemas.InteractionAudience.init(rawValue:))
                let rule = Components.Schemas.InteractionRule(
                    automatic: automatic, manual: manual.map { .init(value1: $0) })
                let change = Components.Schemas.InteractionPolicyChange(
                    reply: target == "reply" ? rule : nil,
                    announce: target == "announce" ? .init(value1: rule) : nil, quote: target == "quote" ? rule : nil)
                patch = .init(defaultInteractionPolicy: .init(value1: change))
            case "language": patch = .init(defaultPostLanguage: input)
            case "languages": patch = .init(timelineLanguages: fields)
            case "alt": patch = .init(requireMediaDescription: enabled)
            case "insert": patch = .init(timelineAutoInsert: enabled)
            case "zone":
                patch = .init(
                    timeZone: input.isEmpty ? TimeZone.current.identifier : input, timeZoneFollowsBrowser: input.isEmpty
                )
            case "locale":
                patch = .init(
                    locale: input.isEmpty ? Locale.preferredLanguages.first : input, localeFollowsBrowser: input.isEmpty
                )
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
        case (.emojis, .edit):
            let parts = target.split(separator: "/", maxSplits: 1)
            guard parts.count == 2 else { throw TimelineLoadError.invalidAnswer }
            let patch = Components.Schemas.UpdateOwnCustomEmojiRequest(
                category: parts[0] == "category" ? input : nil, aliases: parts[0] == "aliases" ? fields : nil)
            switch try await generated.updateOwnCustomEmoji(
                path: .init(id: String(parts[1])), headers: .init(idempotencyKey: key), body: .json(patch))
            {
            case .ok: return
            case .default(let status, let problem): throw Self.timelineError(status: status, problem)
            case .unprocessableContent: throw TimelineLoadError.invalidAnswer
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

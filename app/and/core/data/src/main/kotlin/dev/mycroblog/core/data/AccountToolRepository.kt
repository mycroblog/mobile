package dev.mycroblog.core.data

import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.AuthorizedAppsClient
import dev.mycroblog.core.api.client.CustomEmojisClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.InvitesClient
import dev.mycroblog.core.api.client.PreferencesClient
import dev.mycroblog.core.api.client.SessionsClient
import dev.mycroblog.core.api.client.SupportersClient
import dev.mycroblog.core.api.models.AddAccountAliasRequest
import dev.mycroblog.core.api.models.ChangesChannel
import dev.mycroblog.core.api.models.CreateOwnInviteRequest
import dev.mycroblog.core.api.models.CustomEmojiRequestKind
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.api.models.InteractionPolicyChange
import dev.mycroblog.core.api.models.InteractionRule
import dev.mycroblog.core.api.models.LinkCardSize
import dev.mycroblog.core.api.models.Money
import dev.mycroblog.core.api.models.MuteDomainRequest
import dev.mycroblog.core.api.models.NewCustomEmojiRequest
import dev.mycroblog.core.api.models.NotificationGroup
import dev.mycroblog.core.api.models.NotificationPolicyAction
import dev.mycroblog.core.api.models.NotificationPolicyUpdate
import dev.mycroblog.core.api.models.NotificationSettingCell
import dev.mycroblog.core.api.models.NotificationSettingsUpdate
import dev.mycroblog.core.api.models.NotificationSettingsUpdateChanges
import dev.mycroblog.core.api.models.SetFeaturedTagsRequest
import dev.mycroblog.core.api.models.SupporterListing
import dev.mycroblog.core.api.models.UpdateBadgeChoiceRequest
import dev.mycroblog.core.api.models.UpdateOwnCustomEmojiRequest
import dev.mycroblog.core.api.models.UpdatePreferencesRequest
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.pathValue
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountItem
import dev.mycroblog.core.model.AccountPage
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.DisplayOptions
import dev.mycroblog.core.model.EmojiSubmission
import dev.mycroblog.core.model.ReaderContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject

class AccountToolRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
) : AccountTools {
    private suspend fun client(context: ReaderContext): HttpClient =
        authorizedClient(engine, checkNotNull(accounts.session(context)), dev.mycroblog.core.api.RetryAfterRecorder())

    private fun Money.price() = "$amount $currency"
    private fun toggle(on: Boolean) = if (on) AccountButton.DISABLE else AccountButton.ENABLE
    private fun display(on: Boolean) = if (on) AccountButton.HIDE else AccountButton.DISPLAY
    private fun option(title: String, key: String, enabled: Boolean) =
        AccountItem(title, if (enabled) "On" else "Off", key, listOf(toggle(enabled)))
    private fun rule(title: String, key: String, value: NotificationPolicyAction) =
        AccountItem(title, value.value, key, listOf(AccountButton.CHOOSE), listOf("accept", "filter", "drop"))

    override suspend fun page(context: ReaderContext, section: AccountSection, cursor: String?): AccountPage = (
        if (context.accountId == null) {
            require(
                section == AccountSection.PLANS || section == AccountSection.SUPPORTERS ||
                    section == AccountSection.TIPS || section in publicInformation,
            )
            contextClient(engine, accounts, context)
        } else {
            client(context)
        }
        ).use { http ->
        val prefs = PreferencesClient(http)
        val people = AccountsClient(http)
        val instance = InstanceClient(http)
        val next = cursor?.let(::queryValue)
        val today = LocalDate.now(ZoneOffset.UTC)
        val year = cursor?.toIntOrNull()?.takeIf { it in 1970..today.year } ?: today.year
        when (section) {
            AccountSection.RETENTION -> with(prefs.getAutoDeletePolicy().result()) {
                val rule = serverLimit?.effective
                val age = rule?.minAgeDays ?: minAgeDays
                val state = if (rule?.enabled ?: enabled) "After $age days" else "Disabled"
                val rows = mutableListOf(AccountItem("Automatic deletion", state))
                serverLimit?.let {
                    rows += AccountItem("Server maximum", "${it.maxAgeDays} days")
                    it.enforceFrom?.let { date -> rows += AccountItem("Effective", date.toString()) }
                }
                val exceptions = buildList {
                    if (rule?.keepPinned ?: keepPinned) add("Pinned")
                    if (rule?.keepBookmarked ?: keepBookmarked) add("Bookmarked")
                    if (rule?.keepFavourited ?: keepFavourited) add("Favourites")
                    if (rule?.keepMedia ?: keepMedia) add("Media")
                    if (rule?.keepPolls ?: keepPolls) add("Polls")
                    if ((rule?.keepArticles ?: keepArticles) == true) add("Articles")
                    addAll((rule?.keepVisibilities ?: keepVisibilities).map { it.value })
                }
                if (exceptions.isNotEmpty()) rows += AccountItem("Keep", exceptions.joinToString())
                val boosts = rule?.keepMinBoosts ?: keepMinBoosts
                val stars = rule?.keepMinFavourites ?: keepMinFavourites
                if (boosts > 0) rows += AccountItem("Keep from this many boosts", boosts.toString())
                if (stars > 0) rows += AccountItem("Keep from this many favourites", stars.toString())
                AccountPage(rows)
            }

            AccountSection.PUBLISHING -> with(prefs.getPreferences().result()) {
                val languages = listOf("nobody", "mentioned", "followers", "everyone")
                val choices = languages.flatMapIndexed { index, name ->
                    listOf(name) + languages.drop(index + 1).map { "$name · approve $it" }
                }
                fun audience(title: String, target: String, rule: InteractionRule): AccountItem {
                    val value = rule.automatic.value + (rule.manual?.let { " · approve ${it.value}" } ?: "")
                    return AccountItem(title, value, target, listOf(AccountButton.CHOOSE), choices)
                }
                val language = locale.takeUnless { localeFollowsBrowser }
                val zone = timeZone.takeUnless { timeZoneFollowsBrowser }
                AccountPage(
                    listOf(
                        audience("Replies", "reply", defaultInteractionPolicy.reply),
                        audience("Boosts", "announce", defaultInteractionPolicy.announce),
                        audience("Quotes", "quote", defaultInteractionPolicy.quote),
                        AccountItem(
                            "Default visibility",
                            defaultVisibility.value,
                            "visibility",
                            listOf(AccountButton.CHOOSE),
                            listOf("public", "local", "unlisted", "private"),
                        ),
                        AccountItem("Post language", defaultPostLanguage, "language", listOf(AccountButton.EDIT)),
                        AccountItem(
                            "Timeline languages (comma-separated)",
                            timelineLanguages.joinToString(),
                            "languages",
                            listOf(AccountButton.EDIT),
                        ),
                        option("Require media descriptions", "alt", requireMediaDescription),
                        option("Show new posts automatically", "insert", timelineAutoInsert),
                        AccountItem(
                            "Link previews",
                            linkCardSize.value,
                            "cards",
                            listOf(AccountButton.CHOOSE),
                            listOf("large", "small"),
                        ),
                        AccountItem("Time zone (empty for device)", zone.orEmpty(), "zone", listOf(AccountButton.EDIT)),
                        AccountItem(
                            "Display language (empty for device)",
                            language.orEmpty(),
                            "locale",
                            listOf(AccountButton.EDIT),
                        ),
                    ),
                    options = DisplayOptions(
                        language,
                        zone,
                        timelineAutoInsert,
                        linkCardSize.value == "small",
                        timelineLanguages,
                    ),
                )
            }

            AccountSection.DELIVERY -> AccountPage(
                prefs.getNotificationSettings().result().rows.flatMap { row ->
                    fun cell(channel: String, value: NotificationSettingCell) = AccountItem(
                        row.group.value.replace('_', ' ') + " · " + channel.replace('_', ' '),
                        if (value.enabled) "On" else "Off",
                        "${row.group.value}/$channel",
                        if (value.fixed) emptyList() else listOf(toggle(value.enabled)),
                    )
                    listOfNotNull(cell("in_app", row.inApp), row.email?.let { cell("email", it) })
                },
            )

            AccountSection.REQUESTS -> with(prefs.getNotificationPolicy().result()) {
                AccountPage(
                    listOf(
                        rule("People I do not follow", "following", notFollowing),
                        rule("People who do not follow me", "follower", notFollower),
                        rule("New accounts", "new", newAccount),
                        rule("Unsolicited private mentions", "private", unsolicitedPrivateMention),
                        rule("Limited accounts", "limited", limitedAccount),
                    ),
                )
            }

            AccountSection.TAGS -> AccountPage(
                listOf(
                    AccountItem(
                        "Hashtags (comma-separated)",
                        people.listFeaturedTags().result().items.joinToString {
                            it.name
                        },
                        buttons = listOf(AccountButton.EDIT),
                    ),
                ),
            )

            AccountSection.BADGES -> AccountPage(
                prefs.listBadgeChoices().result().items.map {
                    AccountItem(it.label, target = it.roleId.toString(), buttons = listOf(display(it.displayed)))
                },
            )

            AccountSection.SUBSCRIPTIONS -> with(people.listSubscriptions(cursor = next).result()) {
                AccountPage(
                    items.map {
                        AccountItem(
                            "@${it.acct}",
                            it.displayName,
                            it.id.toString(),
                            listOf(AccountButton.UNSUBSCRIBE),
                        )
                    },
                    nextCursor,
                )
            }

            AccountSection.DOMAINS -> with(people.listDomainMutes(cursor = next).result()) {
                AccountPage(
                    items.map {
                        AccountItem(it.domain, target = it.domain, buttons = listOf(AccountButton.UNMUTE))
                    },
                    nextCursor,
                )
            }

            AccountSection.ALIASES -> AccountPage(
                people.listAccountAliases().result().items.map {
                    AccountItem(
                        it.acct.orEmpty(),
                        it.uri.toString(),
                        it.uri.toString(),
                    )
                },
            )

            AccountSection.SESSIONS -> AccountPage(
                SessionsClient(http).listSessions().result().items.map {
                    AccountItem(
                        it.userAgent.orEmpty(),
                        listOfNotNull(it.ip, it.signedInAt.toString()).joinToString(" · "),
                        it.id.toString(),
                        listOf(AccountButton.REVOKE),
                    )
                },
            )

            AccountSection.APPS -> AccountPage(
                AuthorizedAppsClient(http).listAuthorizedApps().result().items.map {
                    AccountItem(it.name, it.scope, it.id.toString(), listOf(AccountButton.REVOKE))
                },
            )

            AccountSection.INVITES -> with(InvitesClient(http).listOwnInvites(cursor = next).result()) {
                val create = if (cursor == null &&
                    canCreate
                ) {
                    listOf(AccountItem("Invitation", buttons = listOf(AccountButton.CREATE)))
                } else {
                    emptyList()
                }
                AccountPage(
                    create + items.map {
                        AccountItem(
                            it.url.toString(),
                            "${it.state.value} · ${it.uses}/${it.maxUses} · ${it.expiresAt}",
                            it.id.toString(),
                            if (it.state.value == "usable") listOf(AccountButton.REVOKE) else emptyList(),
                        )
                    },
                    nextCursor,
                )
            }

            AccountSection.EMOJIS -> with(CustomEmojisClient(http).listOwnCustomEmojis(cursor = next).result()) {
                val rows = mutableListOf<AccountItem>()
                if (cursor == null) {
                    val quota = limit
                    val usage = "$used / ${quota ?: "Unlimited"} · $pending pending · Resets $resetsAt"
                    rows += AccountItem("Monthly usage", usage)
                    if (quota == null || used < quota) {
                        rows += AccountItem("New custom emoji", buttons = listOf(AccountButton.REQUEST_EMOJI))
                    }
                }
                for (item in items) {
                    val code = ":${item.shortcode}:"
                    rows += AccountItem(
                        code,
                        item.state.value,
                        item.id.toString(),
                        listOf(display(item.visibleInPicker), AccountButton.REPLACE_IMAGE, AccountButton.DELETE),
                    )
                    rows += AccountItem(
                        "$code category",
                        item.category.orEmpty(),
                        "category/${item.id}",
                        listOf(AccountButton.EDIT),
                    )
                    rows += AccountItem(
                        "$code aliases",
                        item.aliases.joinToString(),
                        "aliases/${item.id}",
                        listOf(AccountButton.EDIT),
                    )
                }
                AccountPage(rows, nextCursor)
            }

            AccountSection.EMOJI_REQUESTS -> with(
                CustomEmojisClient(http).listCustomEmojiRequests(cursor = next).result(),
            ) {
                AccountPage(
                    items.map {
                        AccountItem(
                            ":${it.shortcode}:",
                            listOfNotNull(it.createdAt.toString(), it.state.value, it.reason).joinToString(" · "),
                            it.id.toString(),
                            if (it.state.value == "pending") listOf(AccountButton.WITHDRAW) else emptyList(),
                        )
                    },
                    nextCursor,
                )
            }

            AccountSection.DIRECTORY -> AccountPage(
                instance.listCustomEmojis().result().items.map {
                    AccountItem(
                        ":${it.shortcode}:",
                        listOfNotNull(it.category, it.aliases.joinToString()).joinToString(" "),
                    )
                },
            )

            AccountSection.TIPS -> AccountPage(
                instance.getInstanceTipAmounts().result().amounts.map { AccountItem(it.price()) },
            )

            AccountSection.PLANS -> AccountPage(
                instance.listSupporterPlans().result().items.map {
                    AccountItem(
                        it.name,
                        "${it.description}\n${it.monthlyPrice.price()} / month · ${it.yearlyPrice.price()} / year",
                    )
                },
            )

            AccountSection.SUPPORTERS -> with(instance.listInstanceSupporters(cursor = next).result()) {
                AccountPage(items.map { AccountItem("@${it.account.acct}", it.account.displayName) }, nextCursor)
            }

            AccountSection.MEMBERSHIP -> with(SupportersClient(http).getOwnSupporterSubscription().result()) {
                val item = subscription
                if (item == null) {
                    AccountPage(
                        listOf(AccountItem("No subscription", ineligibleReason?.value.orEmpty().replace('_', ' '))),
                    )
                } else {
                    val lines = buildList {
                        add("${item.state.value} · ${item.price.price()} / ${item.interval.value}")
                        add("Started ${item.startedAt}")
                        item.periodEndsAt?.let { add("Period ends $it") }
                        item.graceEndsAt?.let { add("Grace period ends $it") }
                        item.endReason?.let { add(it.value.replace('_', ' ')) }
                        item.scheduledChange?.let {
                            add("${it.effectiveAt} · ${it.planName} · ${it.price.price()} / ${it.interval.value}")
                        }
                    }
                    AccountPage(listOf(AccountItem(item.planName, lines.joinToString("\n"))))
                }
            }

            AccountSection.LISTING -> AccountPage(
                listOf(
                    option("Show me in the supporter list", "listed", prefs.getSupporterListing().result().listed),
                ),
            )

            AccountSection.ABOUT, AccountSection.COSTS, AccountSection.INCOME,
            AccountSection.FINANCE, AccountSection.RATES,
            -> serverBooks(http, section, year, today)

            AccountSection.RESTRICTIONS -> with(instance.listInstanceDomainActions(cursor = next).result()) {
                AccountPage(
                    items.map {
                        AccountItem(it.domain, listOfNotNull(it.kind.value, it.comment).joinToString(" · "))
                    },
                    nextCursor,
                )
            }
        }
    }

    override suspend fun submitEmoji(context: ReaderContext, request: EmojiSubmission, data: ByteArray, mime: String) {
        require(request.valid)
        client(context).use { http ->
            val media = http.uploadAccountImage(data, mime, "emoji")
            val kind = if (request.replacing == null) CustomEmojiRequestKind.CREATE else CustomEmojiRequestKind.IMAGE
            val body = NewCustomEmojiRequest(
                kind,
                shortcode = request.shortcode.takeIf { request.replacing == null },
                emojiId = request.replacing,
                mediaId = media,
            )
            CustomEmojisClient(http).createCustomEmojiRequest(body, UUID.randomUUID().toString()).result()
        }
    }

    override suspend fun apply(
        context: ReaderContext,
        section: AccountSection,
        target: String,
        action: AccountButton,
        input: String,
    ) {
        val key = UUID.randomUUID().toString()
        val enabled = action == AccountButton.ENABLE || action == AccountButton.DISPLAY
        val fields = input.split(',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }
        fun id() = UUID.fromString(target)
        client(context).use { http ->
            val prefs = PreferencesClient(http)
            val people = AccountsClient(http)
            when (section) {
                AccountSection.PUBLISHING -> {
                    val patch = when (target) {
                        "reply", "announce", "quote" -> {
                            val parts = input.split(" · approve ")
                            val rule = InteractionRule(
                                InteractionAudience.fromValue(parts.first()),
                                parts.getOrNull(1)?.let { InteractionAudience.fromValue(it) },
                            )
                            val policy = InteractionPolicyChange(
                                reply = rule.takeIf { target == "reply" },
                                announce = rule.takeIf { target == "announce" },
                                quote = rule.takeIf { target == "quote" },
                            )
                            UpdatePreferencesRequest(defaultInteractionPolicy = policy)
                        }

                        "language" -> UpdatePreferencesRequest(defaultPostLanguage = input)

                        "languages" -> UpdatePreferencesRequest(timelineLanguages = fields)

                        "alt" -> UpdatePreferencesRequest(requireMediaDescription = enabled)

                        "insert" -> UpdatePreferencesRequest(timelineAutoInsert = enabled)

                        "zone" -> UpdatePreferencesRequest(
                            timeZone = input.ifEmpty { java.util.TimeZone.getDefault().id },
                            timeZoneFollowsBrowser = input.isEmpty(),
                        )

                        "locale" -> UpdatePreferencesRequest(
                            locale = input.ifEmpty { java.util.Locale.getDefault().toLanguageTag() },
                            localeFollowsBrowser = input.isEmpty(),
                        )

                        "cards" -> UpdatePreferencesRequest(
                            linkCardSize = LinkCardSize.entries.first {
                                it.value ==
                                    input
                            },
                        )

                        "visibility" -> UpdatePreferencesRequest(
                            defaultVisibility = Visibility.entries.first {
                                it.value ==
                                    input
                            },
                        )

                        else -> error("Unknown preference")
                    }
                    prefs.updatePreferences(patch, key).result()
                }

                AccountSection.DELIVERY -> {
                    val group = NotificationGroup.entries.first { it.value == target.substringBefore('/') }
                    val channel = ChangesChannel.entries.first { it.value == target.substringAfter('/') }
                    val patch = NotificationSettingsUpdateChanges(group, channel, enabled)
                    prefs.updateNotificationSettings(NotificationSettingsUpdate(listOf(patch)), key).result()
                }

                AccountSection.REQUESTS -> {
                    val rule = NotificationPolicyAction.entries.first { it.value == input }
                    val patch = NotificationPolicyUpdate(
                        notFollowing = rule.takeIf { target == "following" },
                        notFollower = rule.takeIf { target == "follower" },
                        newAccount = rule.takeIf { target == "new" },
                        unsolicitedPrivateMention = rule.takeIf { target == "private" },
                        limitedAccount = rule.takeIf { target == "limited" },
                    )
                    prefs.updateNotificationPolicy(patch, key).result()
                }

                AccountSection.TAGS -> people.setFeaturedTags(SetFeaturedTagsRequest(fields), key).result()

                AccountSection.BADGES -> prefs.updateBadgeChoice(UpdateBadgeChoiceRequest(enabled), id(), key).result()

                AccountSection.LISTING -> prefs.updateSupporterListing(SupporterListing(enabled), key).result()

                AccountSection.SUBSCRIPTIONS -> people.unsubscribeAccount(id(), key).result()

                AccountSection.DOMAINS -> if (action == AccountButton.MUTE) {
                    people.muteDomain(MuteDomainRequest(input), key).result()
                    accounts.expireQuotes(context)
                } else {
                    people.unmuteDomain(pathValue(target), key).result()
                }

                AccountSection.ALIASES -> if (action == AccountButton.ALIAS) {
                    people.addAccountAlias(AddAccountAliasRequest(input), key).result()
                } else {
                    people.removeAccountAlias(queryValue(target), key).result()
                }

                AccountSection.SESSIONS -> SessionsClient(http).revokeSession(id(), key).result()

                AccountSection.APPS -> AuthorizedAppsClient(http).revokeAuthorizedApp(id(), key).result()

                AccountSection.INVITES -> if (action == AccountButton.CREATE) {
                    InvitesClient(http).createOwnInvite(CreateOwnInviteRequest(), key).result()
                } else {
                    InvitesClient(http).revokeOwnInvite(id(), key).result()
                }

                AccountSection.EMOJIS -> if (action == AccountButton.DELETE) {
                    CustomEmojisClient(http).deleteOwnCustomEmoji(id(), key).result()
                } else if (action == AccountButton.EDIT) {
                    val patch = UpdateOwnCustomEmojiRequest(
                        category = input.takeIf { target.startsWith("category/") },
                        aliases = fields.takeIf { target.startsWith("aliases/") },
                    )
                    val emoji = UUID.fromString(target.substringAfter('/'))
                    CustomEmojisClient(http).updateOwnCustomEmoji(patch, emoji, key).result()
                } else {
                    CustomEmojisClient(
                        http,
                    ).updateOwnCustomEmoji(UpdateOwnCustomEmojiRequest(visibleInPicker = enabled), id(), key).result()
                }

                AccountSection.EMOJI_REQUESTS -> CustomEmojisClient(http).withdrawCustomEmojiRequest(id(), key).result()

                else -> error("Read-only account section")
            }
            Unit
        }
    }
}

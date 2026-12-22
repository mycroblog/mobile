package dev.mycroblog.core.data

import dev.mycroblog.core.api.RetryAfterRecorder
import dev.mycroblog.core.api.client.AccountsClient
import dev.mycroblog.core.api.client.CustomEmojisClient
import dev.mycroblog.core.api.client.InstanceClient
import dev.mycroblog.core.api.client.NetworkError
import dev.mycroblog.core.api.client.PreferencesClient
import dev.mycroblog.core.api.client.SupportersClient
import dev.mycroblog.core.api.models.AutoDeletePolicy
import dev.mycroblog.core.api.models.AutoDeleteSettings
import dev.mycroblog.core.api.models.ChangesChannel
import dev.mycroblog.core.api.models.CustomEmojiRequest
import dev.mycroblog.core.api.models.CustomEmojiRequestKind
import dev.mycroblog.core.api.models.CustomEmojiState
import dev.mycroblog.core.api.models.InteractionAudience
import dev.mycroblog.core.api.models.InteractionPolicyChange
import dev.mycroblog.core.api.models.InteractionRule
import dev.mycroblog.core.api.models.LinkCardSize
import dev.mycroblog.core.api.models.Money
import dev.mycroblog.core.api.models.MuteDomainRequest
import dev.mycroblog.core.api.models.NewCustomEmojiRequest
import dev.mycroblog.core.api.models.NotificationGroup
import dev.mycroblog.core.api.models.NotificationPolicy
import dev.mycroblog.core.api.models.NotificationPolicyAction
import dev.mycroblog.core.api.models.NotificationPolicyUpdate
import dev.mycroblog.core.api.models.NotificationSettingCell
import dev.mycroblog.core.api.models.NotificationSettings
import dev.mycroblog.core.api.models.NotificationSettingsUpdate
import dev.mycroblog.core.api.models.NotificationSettingsUpdateChanges
import dev.mycroblog.core.api.models.OwnCustomEmoji
import dev.mycroblog.core.api.models.OwnSupporterSubscription
import dev.mycroblog.core.api.models.Preferences as ApiPreferences
import dev.mycroblog.core.api.models.SetFeaturedTagsRequest
import dev.mycroblog.core.api.models.SupporterListing
import dev.mycroblog.core.api.models.UpdateBadgeChoiceRequest
import dev.mycroblog.core.api.models.UpdateOwnCustomEmojiRequest
import dev.mycroblog.core.api.models.UpdatePreferencesRequest
import dev.mycroblog.core.api.models.Visibility
import dev.mycroblog.core.api.pathValue
import dev.mycroblog.core.api.problem
import dev.mycroblog.core.api.queryValue
import dev.mycroblog.core.model.AccountAlias
import dev.mycroblog.core.model.AccountPreferences
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.Audience
import dev.mycroblog.core.model.AudienceRule
import dev.mycroblog.core.model.BillingInterval
import dev.mycroblog.core.model.DomainRestriction
import dev.mycroblog.core.model.EmojiChange
import dev.mycroblog.core.model.EmojiQuota
import dev.mycroblog.core.model.EmojiRequest
import dev.mycroblog.core.model.EmojiRequestState
import dev.mycroblog.core.model.EmojiSubmission
import dev.mycroblog.core.model.Interaction
import dev.mycroblog.core.model.KeptPosts
import dev.mycroblog.core.model.Membership
import dev.mycroblog.core.model.MembershipEnd
import dev.mycroblog.core.model.MembershipRefusal
import dev.mycroblog.core.model.MembershipState
import dev.mycroblog.core.model.NO_LANGUAGE
import dev.mycroblog.core.model.NoticeChannel
import dev.mycroblog.core.model.NoticeDelivery
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.NoticeRule
import dev.mycroblog.core.model.NoticeSender
import dev.mycroblog.core.model.NoticeSwitch
import dev.mycroblog.core.model.OwnEmoji
import dev.mycroblog.core.model.OwnEmojiPage
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.PreferenceChange
import dev.mycroblog.core.model.Price
import dev.mycroblog.core.model.ProfileBadge
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RestrictionKind
import dev.mycroblog.core.model.RetentionPolicy
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.ToolPage
import dev.mycroblog.core.model.chosenLanguage
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

@Singleton
class AccountToolRepository @Inject constructor(
    private val engine: HttpClientEngine,
    private val accounts: AccountRepository,
) : AccountTools {
    /** Runs the writes: leaving a screen does not take back what its reader already asked for. */
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun <T> request(
        client: suspend (RetryAfterRecorder) -> HttpClient,
        block: suspend (HttpClient) -> T,
    ): T {
        val retryAfter = RetryAfterRecorder()
        return try {
            client(retryAfter).use { block(it) }
        } catch (failure: SocialFailure) {
            throw failure.error.toToolFailure(retryAfter.value)
        } catch (_: SerializationException) {
            throw AccountToolFailure(TimelineFailure.Unexpected)
        } catch (_: IOException) {
            throw AccountToolFailure(TimelineFailure.NoAnswer)
        }
    }

    private suspend fun client(context: ReaderContext, retryAfter: RetryAfterRecorder): HttpClient {
        val session = accounts.session(context) ?: throw AccountToolFailure(TimelineFailure.Unexpected, HTTP_FORBIDDEN)
        return authorizedClient(engine, session, retryAfter)
    }

    private suspend fun <T> read(context: ReaderContext, block: suspend (HttpClient) -> T): T =
        withContext(Dispatchers.IO) { request({ client(context, it) }, block) }

    /** Reads what the server shows to everyone. */
    private suspend fun <T> public(context: ReaderContext, block: suspend (InstanceClient) -> T): T =
        withContext(Dispatchers.IO) {
            request({ contextClient(engine, accounts, context, it) }) { block(InstanceClient(it)) }
        }

    /** Sends a write with its idempotency key. */
    private suspend fun <T> write(context: ReaderContext, block: suspend (HttpClient, String) -> T): T = writes.async {
        request({ client(context, it) }) { block(it, UUID.randomUUID().toString()) }
    }.await()

    override suspend fun preferences(context: ReaderContext) =
        read(context) { PreferencesClient(it).getPreferences().socialResult() }.keep(context)

    override suspend fun change(context: ReaderContext, change: PreferenceChange) = write(context) { http, key ->
        PreferencesClient(http).updatePreferences(change.request(), key).socialResult().keep(context)
    }

    /** Shows posts by these preferences from now on, also at the next launch. */
    private suspend fun ApiPreferences.keep(context: ReaderContext): AccountPreferences {
        try {
            accounts.cacheDisplay(context, displayOptions())
        } catch (_: IOException) {
            // The server has them: the next refresh of the account reads them again.
        }
        return toModel()
    }

    override suspend fun delivery(context: ReaderContext) = read(context) {
        PreferencesClient(it).getNotificationSettings().socialResult().toModel()
    }

    override suspend fun deliver(context: ReaderContext, kind: NoticeKind, channel: NoticeChannel, on: Boolean) =
        write(context) { http, key ->
            val change = NotificationSettingsUpdateChanges(
                NotificationGroup.valueOf(kind.name),
                if (channel == NoticeChannel.APP) ChangesChannel.IN_APP else ChangesChannel.EMAIL,
                on,
            )
            PreferencesClient(http).updateNotificationSettings(NotificationSettingsUpdate(listOf(change)), key)
                .socialResult().toModel()
        }

    override suspend fun noticeRules(context: ReaderContext) = read(context) {
        PreferencesClient(it).getNotificationPolicy().socialResult().toModel()
    }

    override suspend fun setNoticeRule(context: ReaderContext, sender: NoticeSender, rule: NoticeRule) =
        write(context) { http, key ->
            val action = NotificationPolicyAction.valueOf(rule.name)
            val change = NotificationPolicyUpdate(
                notFollowing = action.takeIf { sender == NoticeSender.NOT_FOLLOWING },
                notFollower = action.takeIf { sender == NoticeSender.NOT_FOLLOWER },
                newAccount = action.takeIf { sender == NoticeSender.NEW_ACCOUNT },
                unsolicitedPrivateMention = action.takeIf { sender == NoticeSender.PRIVATE_MENTION },
                limitedAccount = action.takeIf { sender == NoticeSender.LIMITED_ACCOUNT },
            )
            PreferencesClient(http).updateNotificationPolicy(change, key).socialResult().toModel()
        }

    override suspend fun retention(context: ReaderContext) = read(context) {
        PreferencesClient(it).getAutoDeletePolicy().socialResult().toModel()
    }

    override suspend fun featuredTags(context: ReaderContext) = read(context) { http ->
        AccountsClient(http).listFeaturedTags().socialResult().items.map { it.name }
    }

    override suspend fun setFeaturedTags(context: ReaderContext, tags: List<String>) = write(context) { http, key ->
        AccountsClient(http).setFeaturedTags(SetFeaturedTagsRequest(tags), key).socialResult().items.map { it.name }
    }

    override suspend fun badges(context: ReaderContext) = read(context) { http ->
        PreferencesClient(http).listBadgeChoices().socialResult().items.map {
            ProfileBadge(it.roleId.toString(), it.label, it.displayed)
        }
    }

    override suspend fun showBadge(context: ReaderContext, id: String, shown: Boolean) = write(context) { http, key ->
        PreferencesClient(http).updateBadgeChoice(UpdateBadgeChoiceRequest(shown), UUID.fromString(id), key)
            .socialResult()
        Unit
    }

    override suspend fun subscriptions(context: ReaderContext, cursor: String?) = read(context) { http ->
        val page = AccountsClient(http).listSubscriptions(cursor = cursor?.let(::queryValue)).socialResult()
        ToolPage(page.items.map { it.toAccount() }, page.nextCursor)
    }

    override suspend fun unsubscribe(context: ReaderContext, id: String) = write(context) { http, key ->
        AccountsClient(http).unsubscribeAccount(UUID.fromString(id), key).socialResult()
        Unit
    }

    override suspend fun mutedDomains(context: ReaderContext, cursor: String?) = read(context) { http ->
        val page = AccountsClient(http).listDomainMutes(cursor = cursor?.let(::queryValue)).socialResult()
        ToolPage(page.items.map { it.domain }, page.nextCursor)
    }

    override suspend fun muteDomain(context: ReaderContext, domain: String) = write(context) { http, key ->
        val muted = AccountsClient(http).muteDomain(MuteDomainRequest(domain), key).socialResult().domain
        accounts.muteServer(context, muted)
        accounts.refreshUnread(context, http)
        muted
    }

    override suspend fun unmuteDomain(context: ReaderContext, domain: String) = write(context) { http, key ->
        AccountsClient(http).unmuteDomain(pathValue(domain), key).socialResult()
        accounts.unmuteServer(context, domain)
        accounts.refreshUnread(context, http)
    }

    override suspend fun aliases(context: ReaderContext) = read(context) { http ->
        AccountsClient(http).listAccountAliases().socialResult().items.map { AccountAlias(it.uri, it.acct) }
    }

    override suspend fun ownEmojis(context: ReaderContext, cursor: String?) = read(context) { http ->
        val page = CustomEmojisClient(http).listOwnCustomEmojis(cursor = cursor?.let(::queryValue)).socialResult()
        OwnEmojiPage(
            EmojiQuota(page.used, page.pending, page.limit, page.resetsAt),
            ToolPage(page.items.map { it.toModel() }, page.nextCursor),
        )
    }

    override suspend fun changeEmoji(context: ReaderContext, id: String, change: EmojiChange) =
        write(context) { http, key ->
            val body = UpdateOwnCustomEmojiRequest(change.inPicker, change.category, change.aliases)
            CustomEmojisClient(http).updateOwnCustomEmoji(body, UUID.fromString(id), key).socialResult().toModel()
        }

    override suspend fun deleteEmoji(context: ReaderContext, id: String) = write(context) { http, key ->
        CustomEmojisClient(http).deleteOwnCustomEmoji(UUID.fromString(id), key).socialResult()
    }

    override suspend fun emojiImageLimit(context: ReaderContext) = public(context) { instance ->
        instance.getInstance().socialResult().limits.maxCustomEmojiBytes
    }

    override suspend fun submitEmoji(context: ReaderContext, request: EmojiSubmission, data: ByteArray, mime: String) {
        require(request.valid)
        write(context) { http, key ->
            val body = NewCustomEmojiRequest(
                if (request.replacing == null) CustomEmojiRequestKind.CREATE else CustomEmojiRequestKind.IMAGE,
                shortcode = request.shortcode.takeIf { request.replacing == null },
                emojiId = request.replacing,
                mediaId = http.uploadAccountImage(data, mime, "emoji"),
            )
            CustomEmojisClient(http).createCustomEmojiRequest(body, key).socialResult()
        }
    }

    override suspend fun emojiRequests(context: ReaderContext, cursor: String?) = read(context) { http ->
        val page = CustomEmojisClient(http).listCustomEmojiRequests(cursor = cursor?.let(::queryValue)).socialResult()
        ToolPage(page.items.map { it.toModel() }, page.nextCursor)
    }

    override suspend fun withdrawEmojiRequest(context: ReaderContext, id: String) = write(context) { http, key ->
        CustomEmojisClient(http).withdrawCustomEmojiRequest(UUID.fromString(id), key).socialResult().toModel()
    }

    override suspend fun membership(context: ReaderContext) = read(context) {
        SupportersClient(it).getOwnSupporterSubscription().socialResult().toModel()
    }

    override suspend fun listed(context: ReaderContext) = read(context) {
        PreferencesClient(it).getSupporterListing().socialResult().listed
    }

    override suspend fun setListed(context: ReaderContext, listed: Boolean) = write(context) { http, key ->
        PreferencesClient(http).updateSupporterListing(SupporterListing(listed), key).socialResult().listed
    }

    override suspend fun supporters(context: ReaderContext, cursor: String?) = public(context) { instance ->
        val page = instance.listInstanceSupporters(cursor = cursor?.let(::queryValue)).socialResult()
        ToolPage(page.items.map { it.account.toAccount() }, page.nextCursor)
    }

    override suspend fun about(context: ReaderContext) = public(context) { serverProfile(it) }

    override suspend fun restrictions(context: ReaderContext, cursor: String?) = public(context) { instance ->
        val page = instance.listInstanceDomainActions(cursor = cursor?.let(::queryValue)).socialResult()
        val items = page.items.map {
            DomainRestriction(it.domain, it.digest, it.kind.name.known(RestrictionKind.UNKNOWN), it.comment)
        }
        ToolPage(items, page.nextCursor)
    }

    private companion object {
        const val HTTP_FORBIDDEN = 403
    }
}

/** The detail of a problem says more to the person who typed what the server refused than its title. */
private fun NetworkError.toToolFailure(retryAfter: String?): AccountToolFailure {
    val status = (this as? NetworkError.Http)?.statusCode
    val detail = (this as? NetworkError.Http)?.problem()?.detail?.takeIf { it.isNotBlank() }
    val failure = toFailure(retryAfter)
    return AccountToolFailure(
        if (detail != null && failure is TimelineFailure.Problem) TimelineFailure.Problem(detail) else failure,
        status,
    )
}

/** The value of this name in the app's own enum, or [unknown] for one of a newer server. */
private inline fun <reified T : Enum<T>> String.known(unknown: T): T =
    enumValues<T>().find { it.name == this } ?: unknown

private fun Visibility.toModel() = PostVisibility.entries.find { it.name == name }

private fun InteractionRule.toModel(): AudienceRule? {
    val automatic = Audience.entries.find { it.name == automatic.name } ?: return null
    return AudienceRule(automatic, Audience.entries.find { it.name == manual?.name })
}

private fun ApiPreferences.toModel() = AccountPreferences(
    rules = listOf(
        Interaction.REPLY to defaultInteractionPolicy.reply.toModel(),
        Interaction.BOOST to defaultInteractionPolicy.announce.toModel(),
        Interaction.QUOTE to defaultInteractionPolicy.quote.toModel(),
    ).mapNotNull { (interaction, rule) -> rule?.let { interaction to it } }.toMap(),
    visibility = defaultVisibility.toModel(),
    postLanguage = defaultPostLanguage.chosenLanguage(),
    requireDescriptions = requireMediaDescription,
    display = displayOptions(),
)

private fun PreferenceChange.request() = when (this) {
    is PreferenceChange.Rule -> {
        val rule = InteractionRule(
            InteractionAudience.valueOf(rule.automatic.name),
            rule.manual?.let { InteractionAudience.valueOf(it.name) },
        )
        UpdatePreferencesRequest(
            defaultInteractionPolicy = InteractionPolicyChange(
                reply = rule.takeIf { interaction == Interaction.REPLY },
                announce = rule.takeIf { interaction == Interaction.BOOST },
                quote = rule.takeIf { interaction == Interaction.QUOTE },
            ),
        )
    }

    is PreferenceChange.Visibility ->
        UpdatePreferencesRequest(defaultVisibility = Visibility.valueOf(visibility.name))

    is PreferenceChange.PostLanguage -> UpdatePreferencesRequest(defaultPostLanguage = language ?: NO_LANGUAGE)

    is PreferenceChange.RequireDescriptions -> UpdatePreferencesRequest(requireMediaDescription = on)

    is PreferenceChange.TimelineLanguages -> UpdatePreferencesRequest(timelineLanguages = languages)

    is PreferenceChange.AutoInsert -> UpdatePreferencesRequest(timelineAutoInsert = on)

    is PreferenceChange.SmallCards ->
        UpdatePreferencesRequest(linkCardSize = if (on) LinkCardSize.SMALL else LinkCardSize.LARGE)

    // What follows the device is still named, for the emails and pages the server writes by itself.
    is PreferenceChange.Zone -> UpdatePreferencesRequest(
        timeZone = zone ?: TimeZone.getDefault().id,
        timeZoneFollowsBrowser = zone == null,
    )

    is PreferenceChange.Language -> UpdatePreferencesRequest(
        locale = language ?: Locale.getDefault().toLanguageTag(),
        localeFollowsBrowser = language == null,
    )
}

private fun NotificationSettings.toModel(): List<NoticeDelivery> = rows.mapNotNull { row ->
    val kind = NoticeKind.entries.find { it.name == row.group.name } ?: return@mapNotNull null
    fun NotificationSettingCell.toModel() = NoticeSwitch(enabled, fixed)
    NoticeDelivery(
        kind,
        buildMap {
            put(NoticeChannel.APP, row.inApp.toModel())
            row.email?.let { put(NoticeChannel.EMAIL, it.toModel()) }
        },
    )
}

private fun NotificationPolicy.toModel(): Map<NoticeSender, NoticeRule> = listOf(
    NoticeSender.NOT_FOLLOWING to notFollowing,
    NoticeSender.NOT_FOLLOWER to notFollower,
    NoticeSender.NEW_ACCOUNT to newAccount,
    NoticeSender.PRIVATE_MENTION to unsolicitedPrivateMention,
    NoticeSender.LIMITED_ACCOUNT to limitedAccount,
).mapNotNull { (sender, action) ->
    NoticeRule.entries.find { it.name == action.name }?.let { sender to it }
}.toMap()

private fun AutoDeleteSettings.toModel(): RetentionPolicy {
    val rule = serverLimit?.effective ?: AutoDeletePolicy(
        enabled,
        minAgeDays,
        keepPinned,
        keepBookmarked,
        keepFavourited,
        keepMedia,
        keepPolls,
        keepArticles,
        keepVisibilities,
        keepMinBoosts,
        keepMinFavourites,
    )
    return RetentionPolicy(
        enabled = rule.enabled,
        days = rule.minAgeDays,
        kept = buildSet {
            if (rule.keepPinned) add(KeptPosts.PINNED)
            if (rule.keepBookmarked) add(KeptPosts.BOOKMARKED)
            if (rule.keepFavourited) add(KeptPosts.FAVOURITED)
            if (rule.keepMedia) add(KeptPosts.MEDIA)
            if (rule.keepPolls) add(KeptPosts.POLLS)
            if (rule.keepArticles == true) add(KeptPosts.ARTICLES)
        },
        keptVisibilities = rule.keepVisibilities.mapNotNull { it.toModel() },
        keptBoosts = rule.keepMinBoosts,
        keptFavourites = rule.keepMinFavourites,
        serverMaximumDays = serverLimit?.maxAgeDays,
        enforcedFrom = serverLimit?.enforceFrom,
    )
}

private fun OwnCustomEmoji.toModel() = OwnEmoji(
    id = id.toString(),
    shortcode = shortcode,
    image = url?.toString(),
    staticImage = staticUrl?.toString(),
    enabled = state != CustomEmojiState.DISABLED,
    inPicker = visibleInPicker,
    category = category.orEmpty(),
    aliases = aliases,
)

private fun CustomEmojiRequest.toModel() = EmojiRequest(
    id = id.toString(),
    shortcode = shortcode,
    image = url?.toString(),
    staticImage = staticUrl?.toString(),
    replaces = kind == CustomEmojiRequestKind.IMAGE,
    state = state.name.known(EmojiRequestState.UNKNOWN),
    reason = reason?.takeIf { it.isNotBlank() },
    createdAt = createdAt,
)

private fun Money.toModel() = Price(amount, currency)

private fun OwnSupporterSubscription.toModel() = Membership(
    subscription = subscription?.let { item ->
        Membership.Subscription(
            plan = item.planName,
            state = item.state.name.known(MembershipState.UNKNOWN),
            price = item.price.toModel(),
            interval = item.interval.name.known(BillingInterval.UNKNOWN),
            startedAt = item.startedAt,
            periodEndsAt = item.periodEndsAt,
            graceEndsAt = item.graceEndsAt,
            end = item.endReason?.name?.known(MembershipEnd.UNKNOWN),
            next = item.scheduledChange?.let {
                Membership.Change(
                    it.planName,
                    it.price.toModel(),
                    it.interval.name.known(BillingInterval.UNKNOWN),
                    it.effectiveAt,
                )
            },
        )
    },
    refusal = ineligibleReason?.name?.known(MembershipRefusal.UNKNOWN),
)

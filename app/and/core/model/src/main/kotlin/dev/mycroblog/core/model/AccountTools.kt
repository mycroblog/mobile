package dev.mycroblog.core.model

import kotlin.time.Instant
import kotlinx.serialization.Serializable

/** How the reader of a context shows posts: the choices of the account's preferences that the app follows. */
@Serializable
data class DisplayOptions(
    val language: String? = null,
    val zone: String? = null,
    val autoInsert: Boolean = true,
    val smallCards: Boolean = false,
    val languages: List<String> = emptyList(),
) {
    fun accepts(language: String?) = language.chosenLanguage() == null || languages.isEmpty() ||
        languages.any { it.equals(language, true) }
}

/** One page of a list the server keeps, and the cursor of the page after it, or null at the end. */
data class ToolPage<T>(val items: List<T>, val next: String? = null)

/** Whom a post lets interact with it, narrowest first. */
enum class Audience { NOBODY, MENTIONED, FOLLOWERS, EVERYONE }

enum class Interaction { REPLY, BOOST, QUOTE }

/** Who may do something at once ([automatic]), and who may ask to ([manual]), who is always a wider audience. */
data class AudienceRule(val automatic: Audience, val manual: Audience? = null) {
    /** The audiences that may be let to ask. */
    val askable: List<Audience> get() = Audience.entries.filter { it > automatic }

    /** This rule with another [automatic] audience, without the one to ask when it is no longer wider. */
    fun letting(automatic: Audience) = AudienceRule(automatic, manual?.takeIf { it > automatic })
}

/** The preferences the account keeps on its server. */
data class AccountPreferences(
    val rules: Map<Interaction, AudienceRule>,
    val visibility: PostVisibility?,
    /** Null when new posts take the language of the device. */
    val postLanguage: String?,
    val requireDescriptions: Boolean,
    val display: DisplayOptions,
)

/** One change of the [AccountPreferences]. A null zone or language follows the device. */
sealed interface PreferenceChange {
    data class Rule(val interaction: Interaction, val rule: AudienceRule) : PreferenceChange
    data class Visibility(val visibility: PostVisibility) : PreferenceChange
    data class PostLanguage(val language: String?) : PreferenceChange
    data class RequireDescriptions(val on: Boolean) : PreferenceChange
    data class TimelineLanguages(val languages: List<String>) : PreferenceChange
    data class AutoInsert(val on: Boolean) : PreferenceChange
    data class SmallCards(val on: Boolean) : PreferenceChange
    data class Zone(val zone: String?) : PreferenceChange
    data class Language(val language: String?) : PreferenceChange

    /** [preferences] as they are once the server accepted this change. */
    fun applyTo(preferences: AccountPreferences): AccountPreferences = when (this) {
        is Rule -> preferences.copy(rules = preferences.rules + (interaction to rule))
        is Visibility -> preferences.copy(visibility = visibility)
        is PostLanguage -> preferences.copy(postLanguage = language)
        is RequireDescriptions -> preferences.copy(requireDescriptions = on)
        is TimelineLanguages -> preferences.copy(display = preferences.display.copy(languages = languages))
        is AutoInsert -> preferences.copy(display = preferences.display.copy(autoInsert = on))
        is SmallCards -> preferences.copy(display = preferences.display.copy(smallCards = on))
        is Zone -> preferences.copy(display = preferences.display.copy(zone = zone))
        is Language -> preferences.copy(display = preferences.display.copy(language = language))
    }
}

/** What the server notifies the account of. Each kind is delivered in the app and maybe by email. */
enum class NoticeKind {
    MENTION,
    QUOTE,
    BOOST,
    FAVOURITE,
    REACTION,
    INTERACTION_REQUEST,
    STATUS,
    POLL_CLOSED,
    SCHEDULED_STATUS_FAILED,
    AUTO_DELETE_LIMIT,
    FOLLOW,
    FOLLOW_REQUEST,
    FOLLOW_ACCEPTED,
    ACCOUNT_MOVED,
    EVENT,
    VOICE,
    ANNOUNCEMENT,
    MODERATION,
    SUPPORTER,
    SERVICE_CLOSURE,
    ADMIN_REPORT,
    ADMIN_SIGN_UP,
    ADMIN_APPEAL,
    ADMIN_CUSTOM_EMOJI_REQUEST,
    ADMIN_ACCOUNT_MOVED,
    ADMIN_WEBHOOK_DISABLED,
    ADMIN_HOOK_FAILING,
    ADMIN_HOOK_APPEAL,
    ADMIN_DOMAIN_LIST_FAILING,
    ADMIN_SERVICE_CLOSURE_DUE,
    ADMIN_ERROR_GROUP,
}

enum class NoticeChannel { APP, EMAIL }

/** Whether a kind is delivered over a channel; a [fixed] one is not the account's to change. */
data class NoticeSwitch(val on: Boolean, val fixed: Boolean)

data class NoticeDelivery(val kind: NoticeKind, val channels: Map<NoticeChannel, NoticeSwitch>)

/** The people whose notifications a rule can hold back. */
enum class NoticeSender { NOT_FOLLOWING, NOT_FOLLOWER, NEW_ACCOUNT, PRIVATE_MENTION, LIMITED_ACCOUNT }

enum class NoticeRule { ACCEPT, FILTER, DROP }

enum class KeptPosts { PINNED, BOOKMARKED, FAVOURITED, MEDIA, POLLS, ARTICLES }

/** When the server deletes the account's posts, as the account chose or as the server's own limit bounds it. */
data class RetentionPolicy(
    val enabled: Boolean,
    val days: Int,
    val kept: Set<KeptPosts>,
    val keptVisibilities: List<PostVisibility>,
    /** Posts with at least this many boosts or favourites are kept; 0 keeps none for it. */
    val keptBoosts: Int,
    val keptFavourites: Int,
    val serverMaximumDays: Int?,
    val enforcedFrom: Instant?,
)

data class ProfileBadge(val id: String, val label: String, val shown: Boolean)

/** Another account of the same person, at [uri]. */
data class AccountAlias(val uri: String, val handle: String?)

/** How many custom emoji the account asked for this month. A null [limit] is no limit. */
data class EmojiQuota(val used: Int, val pending: Int, val limit: Int?, val resetsAt: Instant) {
    val left: Boolean get() = limit == null || used < limit
}

/** A custom emoji the account made. Posts show it only while the server keeps it [enabled]. */
data class OwnEmoji(
    val id: String,
    val shortcode: String,
    val image: String?,
    val staticImage: String?,
    val enabled: Boolean,
    val inPicker: Boolean,
    val category: String,
    val aliases: List<String>,
)

data class OwnEmojiPage(val quota: EmojiQuota, val emojis: ToolPage<OwnEmoji>)

/** A change of an [OwnEmoji]; what is null stays. */
data class EmojiChange(val inPicker: Boolean? = null, val category: String? = null, val aliases: List<String>? = null)

enum class EmojiRequestState { PENDING, APPROVED, REJECTED, WITHDRAWN, LAPSED, UNKNOWN }

/** A request for a new custom emoji, or for a new image of one when [replaces]. */
data class EmojiRequest(
    val id: String,
    val shortcode: String,
    val image: String?,
    val staticImage: String?,
    val replaces: Boolean,
    val state: EmojiRequestState,
    val reason: String?,
    val createdAt: Instant,
)

/** The image of a new emoji called [shortcode], or a new image of the emoji [replacing]. */
data class EmojiSubmission(val shortcode: String, val replacing: String? = null) {
    val valid: Boolean get() = replacing != null || isShortcode(shortcode)

    companion object {
        fun isShortcode(text: String): Boolean = text.matches(Regex("[A-Za-z0-9_]{2,30}"))
    }
}

/** An amount of money: [amount] is a decimal number, [currency] an ISO 4217 code. */
data class Price(val amount: String, val currency: String)

enum class BillingInterval { MONTH, YEAR, UNKNOWN }

enum class MembershipState { PENDING, ACTIVE, CANCELING, PAST_DUE, LAPSED, EXPIRED, REVOKED, ABANDONED, UNKNOWN }

enum class MembershipEnd {
    LAPSED,
    REVERSED,
    PLAN_RETIRED,
    ACCOUNT_SUSPENDED,
    ACCOUNT_CLOSED,
    STAFF,
    CANCELED,
    UNKNOWN,
}

/** Why the account cannot subscribe. */
enum class MembershipRefusal { NOT_LOCAL, EMAIL_UNVERIFIED, RESTRICTED, UNKNOWN }

/** The account's support of its server: the subscription, or null, and why there can be none, or null when it can. */
data class Membership(val subscription: Subscription?, val refusal: MembershipRefusal?) {
    data class Subscription(
        val plan: String,
        val state: MembershipState,
        val price: Price,
        val interval: BillingInterval,
        val startedAt: Instant,
        val periodEndsAt: Instant?,
        val graceEndsAt: Instant?,
        val end: MembershipEnd?,
        val next: Change?,
    )

    /** The plan the subscription changes to [at] a time. */
    data class Change(val plan: String, val price: Price, val interval: BillingInterval, val at: Instant)
}

/** What a server does about another one. */
enum class RestrictionKind { LIMIT, SUSPEND, UNKNOWN }

/** Another server that this one restricts. Its [domain] can be partly hidden; the [digest] is of the whole. */
data class DomainRestriction(val domain: String, val digest: String, val kind: RestrictionKind, val comment: String?)

/** A request of [AccountTools] failed with [failure], which the server answered with [status] when it answered. */
class AccountToolFailure(val failure: TimelineFailure, val status: Int? = null) : Exception("$failure ($status)") {
    /** The server keeps this from the account or from apps, or does not have it. */
    val unavailable: Boolean get() = status == 403 || status == 404
}

/**
 * What an account manages on its own server. Every call throws an [AccountToolFailure] when it does not succeed. A
 * write that was started ends, whether or not its caller still waits for it.
 */
interface AccountTools {
    suspend fun preferences(context: ReaderContext): AccountPreferences
    suspend fun change(context: ReaderContext, change: PreferenceChange): AccountPreferences

    suspend fun delivery(context: ReaderContext): List<NoticeDelivery>
    suspend fun deliver(
        context: ReaderContext,
        kind: NoticeKind,
        channel: NoticeChannel,
        on: Boolean,
    ): List<NoticeDelivery>

    suspend fun noticeRules(context: ReaderContext): Map<NoticeSender, NoticeRule>
    suspend fun setNoticeRule(
        context: ReaderContext,
        sender: NoticeSender,
        rule: NoticeRule,
    ): Map<NoticeSender, NoticeRule>

    suspend fun retention(context: ReaderContext): RetentionPolicy

    /** The hashtags on the account's profile, in their order and without `#`. */
    suspend fun featuredTags(context: ReaderContext): List<String>
    suspend fun setFeaturedTags(context: ReaderContext, tags: List<String>): List<String>

    suspend fun badges(context: ReaderContext): List<ProfileBadge>
    suspend fun showBadge(context: ReaderContext, id: String, shown: Boolean)

    /** The accounts whose new posts the account is notified of. */
    suspend fun subscriptions(context: ReaderContext, cursor: String? = null): ToolPage<Account>
    suspend fun unsubscribe(context: ReaderContext, id: String)

    suspend fun mutedDomains(context: ReaderContext, cursor: String? = null): ToolPage<String>

    /** Returns the domain as the server keeps it. */
    suspend fun muteDomain(context: ReaderContext, domain: String): String
    suspend fun unmuteDomain(context: ReaderContext, domain: String)

    suspend fun aliases(context: ReaderContext): List<AccountAlias>

    suspend fun ownEmojis(context: ReaderContext, cursor: String? = null): OwnEmojiPage
    suspend fun changeEmoji(context: ReaderContext, id: String, change: EmojiChange): OwnEmoji
    suspend fun deleteEmoji(context: ReaderContext, id: String)

    /** The largest file in bytes that the server takes for a custom emoji; null when it does not tell. */
    suspend fun emojiImageLimit(context: ReaderContext): Long?
    suspend fun submitEmoji(context: ReaderContext, request: EmojiSubmission, data: ByteArray, mime: String)

    suspend fun emojiRequests(context: ReaderContext, cursor: String? = null): ToolPage<EmojiRequest>
    suspend fun withdrawEmojiRequest(context: ReaderContext, id: String): EmojiRequest

    suspend fun membership(context: ReaderContext): Membership

    /** Whether the account appears among the [supporters] of its server. */
    suspend fun listed(context: ReaderContext): Boolean
    suspend fun setListed(context: ReaderContext, listed: Boolean): Boolean

    // What a server shows to everyone, also to a reader without an account.
    suspend fun supporters(context: ReaderContext, cursor: String? = null): ToolPage<Account>
    suspend fun about(context: ReaderContext): ServerProfile
    suspend fun restrictions(context: ReaderContext, cursor: String? = null): ToolPage<DomainRestriction>
}

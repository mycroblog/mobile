package dev.mycroblog.feature.settings.impl

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountItem
import dev.mycroblog.core.model.AccountSection

internal val AccountItem.toggle: AccountButton?
    get() = buttons.firstOrNull {
        it == AccountButton.DISABLE || it == AccountButton.ENABLE || it == AccountButton.DISPLAY ||
            it == AccountButton.HIDE
    }

internal val AccountItem.checked: Boolean?
    get() = toggle?.let { it == AccountButton.DISABLE || it == AccountButton.HIDE }

internal val AccountItem.interaction: Boolean
    get() = target == "reply" || target == "announce" || target == "quote"

private val notificationTitles = mapOf(
    "mention" to R.string.notice_mention,
    "follow" to R.string.notice_follow,
    "follow_request" to R.string.notice_follow_request,
    "follow_accepted" to R.string.notice_follow_accepted,
    "boost" to R.string.notice_boost,
    "favourite" to R.string.notice_favourite,
    "reaction" to R.string.notice_reaction,
    "quote" to R.string.notice_quote,
    "interaction_request" to R.string.notice_interaction_request,
    "poll_closed" to R.string.notice_poll_closed,
    "account_moved" to R.string.notice_account_moved,
    "voice" to R.string.notice_voice,
    "event" to R.string.notice_event,
    "status" to R.string.notice_status,
    "admin_report" to R.string.notice_admin_report,
    "admin_sign_up" to R.string.notice_admin_sign_up,
    "admin_appeal" to R.string.notice_admin_appeal,
    "admin_webhook_disabled" to R.string.notice_admin_webhook_disabled,
    "admin_hook_failing" to R.string.notice_admin_hook_failing,
    "admin_hook_appeal" to R.string.notice_admin_hook_appeal,
    "admin_domain_list_failing" to R.string.notice_admin_domain_list_failing,
    "admin_custom_emoji_request" to R.string.notice_admin_custom_emoji_request,
    "admin_account_moved" to R.string.notice_admin_account_moved,
    "admin_service_closure_due" to R.string.notice_admin_service_closure_due,
    "admin_error_group" to R.string.notice_admin_error_group,
    "moderation" to R.string.notice_moderation,
    "service_closure" to R.string.notice_service_closure,
    "supporter" to R.string.notice_supporter,
    "announcement" to R.string.notice_announcement,
    "auto_delete_limit" to R.string.notice_auto_delete_limit,
    "scheduled_status_failed" to R.string.notice_scheduled_status_failed,
)

internal fun AccountItem.labelId(section: AccountSection): Int? = when (section) {
    AccountSection.PUBLISHING -> when (target) {
        "visibility" -> R.string.pref_visibility
        "reply" -> R.string.pref_reply
        "announce" -> R.string.pref_announce
        "quote" -> R.string.pref_quote
        "language" -> R.string.pref_language
        "languages" -> R.string.pref_languages
        "alt" -> R.string.pref_alt
        "insert" -> R.string.pref_insert
        "cards" -> R.string.pref_cards
        "zone" -> R.string.pref_zone
        "locale" -> R.string.pref_locale
        else -> null
    }

    AccountSection.REQUESTS -> when (target) {
        "following" -> R.string.pref_following
        "follower" -> R.string.pref_follower
        "new" -> R.string.pref_new
        "private" -> R.string.pref_private
        "limited" -> R.string.pref_limited
        else -> null
    }

    AccountSection.DELIVERY -> notificationTitles[target.substringBefore('/')]

    AccountSection.RETENTION -> when (title) {
        "Automatic deletion" -> R.string.tools_web_account_auto_delete
        "Server maximum" -> R.string.pref_retention_maximum
        "Effective" -> R.string.pref_retention_effective
        "Keep" -> R.string.pref_retention_keep
        "Keep from this many boosts" -> R.string.pref_retention_boosts
        "Keep from this many favourites" -> R.string.pref_retention_favourites
        else -> null
    }

    AccountSection.TAGS -> R.string.pref_tags.takeIf { buttons == listOf(AccountButton.EDIT) }

    AccountSection.EMOJIS -> when {
        target.isNotEmpty() -> null
        title == "Monthly usage" -> R.string.pref_monthly
        title == "New custom emoji" -> R.string.pref_new_emoji
        else -> null
    }

    else -> null
}

/** Translate app-defined controls only. Account names, custom labels and server rules remain verbatim. */
@Composable
internal fun AccountItem.titleFor(section: AccountSection): String {
    if (section == AccountSection.EMOJIS) {
        if (target.startsWith(
                "category/",
            )
        ) {
            return stringResource(R.string.pref_category, title.removeSuffix(" category"))
        }
        if (target.startsWith("aliases/")) return stringResource(R.string.pref_aliases, title.removeSuffix(" aliases"))
    }
    val id = labelId(section) ?: return title
    if (section != AccountSection.DELIVERY) return stringResource(id)
    val channel = if (target.endsWith("/email")) R.string.pref_channel_email else R.string.pref_channel_app
    return stringResource(channel, stringResource(id))
}

private fun choiceLabel(value: String): Int? = when (value) {
    "public" -> R.string.pref_public
    "local" -> R.string.pref_local
    "unlisted" -> R.string.pref_unlisted
    "followers", "private" -> R.string.pref_followers
    "mentioned", "direct" -> R.string.pref_mentioned
    "nobody" -> R.string.pref_nobody
    "everyone" -> R.string.pref_everyone
    "large" -> R.string.pref_large
    "small" -> R.string.pref_small
    "accept" -> R.string.pref_accept
    "filter" -> R.string.pref_filter
    "drop" -> R.string.pref_drop
    else -> null
}

@Composable
internal fun AccountItem.displayChoice(value: String): String {
    val parts = if (interaction) value.split(" · approve ") else listOf(value)
    val immediately = choiceLabel(parts.first()) ?: return value
    if (parts.size == 1) return stringResource(immediately)
    val approval = choiceLabel(parts[1]) ?: return value
    return stringResource(R.string.pref_approval, stringResource(immediately), stringResource(approval))
}

@Composable
private fun retention(value: String): String {
    val label = when (value) {
        "Pinned" -> R.string.pref_retention_pinned
        "Bookmarked" -> R.string.pref_retention_bookmarked
        "Favourites" -> R.string.notice_favourite
        "Media" -> R.string.pref_retention_media
        "Polls" -> R.string.pref_retention_polls
        "Articles" -> R.string.pref_retention_articles
        else -> choiceLabel(value)
    }
    return if (label == null) value else stringResource(label)
}

@Composable
internal fun AccountItem.detailFor(section: AccountSection): String {
    if (choices.isNotEmpty()) return displayChoice(detail)
    if (section == AccountSection.DELIVERY && toggle == null) {
        val enabled = stringResource(if (detail == "On") R.string.pref_on else R.string.pref_off)
        return enabled + " · " + stringResource(R.string.pref_fixed)
    }
    if (section == AccountSection.RETENTION) {
        when (title) {
            "Automatic deletion" -> {
                if (detail == "Disabled") return stringResource(R.string.pref_retention_disabled)
                return stringResource(
                    R.string.pref_retention_period,
                    detail.removePrefix("After ").removeSuffix(" days"),
                )
            }

            "Server maximum" -> return stringResource(R.string.pref_retention_days, detail.removeSuffix(" days"))

            "Keep" -> return detail.split(", ").map { retention(it) }.joinToString()
        }
    }
    if (section == AccountSection.EMOJIS && title == "Monthly usage" && target.isEmpty()) {
        val parts = detail.split(" · ")
        val counts = parts.first().split(" / ")
        if (parts.size == 3 && counts.size == 2) {
            val limit = if (counts[1] == "Unlimited") stringResource(R.string.pref_unlimited) else counts[1]
            return stringResource(
                R.string.pref_usage,
                counts[0],
                limit,
                parts[1].removeSuffix(" pending"),
                parts[2].removePrefix("Resets "),
            )
        }
    }
    return detail
}

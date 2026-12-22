package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.model.NotificationDetails
import dev.mycroblog.core.model.NotificationItem

/**
 * What a notification tells besides its sentence, a line for each fact. A value of the server that this app does not
 * know says nothing.
 */
@Composable
internal fun noticeLines(item: NotificationItem): List<String> {
    val details = item.details
    if (details.reaction != null) return emptyList()
    val date = details.date?.let { readerDate(it) }
    return listOfNotNull(
        details.subject,
        reasonOf(item.type, details.reason)?.let { stringResource(it) },
        details.note,
        date?.let { dateOf(item.type, details)?.let { text -> stringResource(text, date) } },
        details.exportUntil?.let { stringResource(R.string.notice_export_until, readerDate(it)) },
        details.days?.takeIf { date != null }?.let {
            pluralStringResource(R.plurals.notice_retention, it, it, date.orEmpty())
        },
        details.followersLost?.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.notice_followers_lost, it, it)
        },
        details.followingLost?.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.notice_following_lost, it, it)
        },
    )
}

private fun reasonOf(type: String, reason: String?): Int? = when (type) {
    "scheduled_status_failed" -> when (reason) {
        "restricted" -> R.string.notice_draft_restricted
        "reply_unavailable" -> R.string.notice_draft_reply
        "quote_unavailable" -> R.string.notice_draft_quote
        "media_unavailable" -> R.string.notice_draft_media
        "invalid" -> R.string.notice_draft_invalid
        "rejected" -> R.string.notice_draft_rejected
        else -> null
    }

    "account_moved", "admin_account_moved" -> when (reason) {
        "followed" -> R.string.notice_move_followed
        "requested" -> R.string.notice_move_requested
        "blocking" -> R.string.notice_move_blocking
        "blocked_by" -> R.string.notice_move_blocked
        "domain_muted" -> R.string.notice_move_muted
        else -> null
    }

    "moderation_notice", "appeal_decided", "hook_appeal_decided" -> when (reason) {
        "pending" -> R.string.notice_appeal_pending
        "upheld" -> R.string.notice_appeal_upheld
        "overturned" -> R.string.notice_appeal_overturned
        else -> null
    }

    "custom_emoji_request_decided" -> when (reason) {
        "approved" -> R.string.notice_emoji_approved
        "rejected" -> R.string.notice_emoji_rejected
        "withdrawn" -> R.string.notice_emoji_withdrawn
        "lapsed" -> R.string.notice_emoji_lapsed
        else -> null
    }

    "service_closure", "supporter_service_closure", "admin_service_closure_due" -> when (reason) {
        "announced" -> R.string.notice_closure_announced
        "rescheduled" -> R.string.notice_closure_rescheduled
        "withdrawn" -> R.string.notice_closure_withdrawn
        else -> null
    }

    "relationships_severed" -> when (reason) {
        "domain_suspension" -> R.string.notice_severed_domain
        "account_suspension" -> R.string.notice_severed_account
        "allowlist_cutoff" -> R.string.notice_severed_allowlist
        else -> null
    }

    else -> null
}

private fun dateOf(type: String, details: NotificationDetails): Int? = when (type) {
    "scheduled_status_failed" -> R.string.notice_planned

    "moderation_notice" -> R.string.notice_until

    "supporter_payment_failed" -> R.string.notice_pay_by

    "supporter_subscription_ended", "supporter_plan_retired" -> R.string.notice_plan_ends

    "service_closure", "supporter_service_closure", "admin_service_closure_due" ->
        R.string.notice_closes.takeIf { details.reason != "withdrawn" }

    else -> null
}

package dev.mycroblog.feature.notifications.impl

internal fun notificationKind(type: String): Int = when (type) {
    "poll_closed" -> R.string.notice_kind_poll_closed
    "moderation_notice" -> R.string.notice_kind_moderation_notice
    "report_resolved" -> R.string.notice_kind_report_resolved
    "admin_report" -> R.string.notice_kind_admin_report
    "admin_sign_up" -> R.string.notice_kind_admin_sign_up
    "relationships_severed" -> R.string.notice_kind_relationships_severed
    "appeal_decided" -> R.string.notice_kind_appeal_decided
    "admin_appeal" -> R.string.notice_kind_admin_appeal
    "admin_webhook_disabled" -> R.string.notice_kind_admin_webhook_disabled
    "admin_hook_failing" -> R.string.notice_kind_admin_hook_failing
    "admin_domain_list_failing" -> R.string.notice_kind_admin_domain_list_failing
    "admin_custom_emoji_request" -> R.string.notice_kind_admin_custom_emoji_request
    "custom_emoji_request_decided" -> R.string.notice_kind_custom_emoji_request_decided
    "supporter_payment_failed" -> R.string.notice_kind_supporter_payment_failed
    "supporter_subscription_ended" -> R.string.notice_kind_supporter_subscription_ended
    "supporter_plan_retired" -> R.string.notice_kind_supporter_plan_retired
    "account_moved" -> R.string.notice_kind_account_moved
    "admin_account_moved" -> R.string.notice_kind_admin_account_moved
    "service_closure" -> R.string.notice_kind_service_closure
    "admin_service_closure_due" -> R.string.notice_kind_admin_service_closure_due
    "supporter_service_closure" -> R.string.notice_kind_supporter_service_closure
    "voice_room_started" -> R.string.notice_kind_voice_room_started
    "voice_room_invited" -> R.string.notice_kind_voice_room_invited
    "admin_error_group" -> R.string.notice_kind_admin_error_group
    "announcement" -> R.string.notice_kind_announcement
    "admin_hook_appeal" -> R.string.notice_kind_admin_hook_appeal
    "hook_appeal_decided" -> R.string.notice_kind_hook_appeal_decided
    "auto_delete_limit" -> R.string.notice_kind_auto_delete_limit
    "scheduled_status_failed" -> R.string.notice_kind_scheduled_status_failed
    "event_invited" -> R.string.notice_kind_event_invited
    "event_schedule_confirmed" -> R.string.notice_kind_event_schedule_confirmed
    "event_changed" -> R.string.notice_kind_event_changed
    "event_canceled" -> R.string.notice_kind_event_canceled
    "event_reminder" -> R.string.notice_kind_event_reminder
    "event_started" -> R.string.notice_kind_event_started
    "event_room_unavailable" -> R.string.notice_kind_event_room_unavailable
    "event_board_posted" -> R.string.notice_kind_event_board_posted
    "reply_request" -> R.string.notice_kind_reply_request
    "boost_request" -> R.string.notice_kind_boost_request
    "quote_request" -> R.string.notice_kind_quote_request
    "interaction_accepted" -> R.string.notice_kind_interaction_accepted
    "interaction_rejected" -> R.string.notice_kind_interaction_rejected
    else -> R.string.notice_kind_unknown
}

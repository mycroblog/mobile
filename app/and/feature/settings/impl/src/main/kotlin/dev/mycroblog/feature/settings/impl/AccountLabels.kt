package dev.mycroblog.feature.settings.impl

import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountSection

internal fun AccountSection.label() = when (this) {
    AccountSection.RETENTION -> R.string.tools_web_account_auto_delete
    AccountSection.PUBLISHING -> R.string.tools_publishing
    AccountSection.DELIVERY -> R.string.tools_delivery
    AccountSection.REQUESTS -> R.string.tools_requests
    AccountSection.TAGS -> R.string.tools_tags
    AccountSection.BADGES -> R.string.tools_badges
    AccountSection.SUBSCRIPTIONS -> R.string.tools_subscriptions
    AccountSection.DOMAINS -> R.string.tools_domains
    AccountSection.ALIASES -> R.string.tools_aliases
    AccountSection.SESSIONS -> R.string.tools_sessions
    AccountSection.APPS -> R.string.tools_apps
    AccountSection.INVITES -> R.string.tools_invites
    AccountSection.EMOJIS -> R.string.tools_emojis
    AccountSection.EMOJI_REQUESTS -> R.string.tools_emoji_requests
    AccountSection.DIRECTORY -> R.string.tools_directory
    AccountSection.TIPS -> R.string.tools_tips
    AccountSection.PLANS -> R.string.tools_plans
    AccountSection.SUPPORTERS -> R.string.tools_supporters
    AccountSection.MEMBERSHIP -> R.string.tools_membership
    AccountSection.LISTING -> R.string.tools_listing
    AccountSection.ABOUT -> R.string.tools_about
    AccountSection.FINANCE -> R.string.tools_finance
    AccountSection.COSTS -> R.string.tools_costs
    AccountSection.INCOME -> R.string.tools_income
    AccountSection.RATES -> R.string.tools_rates
    AccountSection.RESTRICTIONS -> R.string.tools_restrictions
}

internal fun AccountButton.label() = when (this) {
    AccountButton.REVOKE -> R.string.tools_revoke
    AccountButton.UNMUTE -> R.string.tools_unmute
    AccountButton.REMOVE -> R.string.tools_remove
    AccountButton.UNSUBSCRIBE -> R.string.tools_unsubscribe
    AccountButton.DISPLAY -> R.string.tools_display
    AccountButton.HIDE -> R.string.tools_hide
    AccountButton.WITHDRAW -> R.string.tools_withdraw
    AccountButton.DELETE -> R.string.tools_delete
    AccountButton.MUTE -> R.string.tools_mute
    AccountButton.ALIAS -> R.string.tools_alias
    AccountButton.CREATE -> R.string.tools_create
    AccountButton.REQUEST_EMOJI -> R.string.tools_request_emoji
    AccountButton.REPLACE_IMAGE -> R.string.tools_replace_image
    AccountButton.EDIT -> R.string.tools_edit
    AccountButton.ENABLE -> R.string.tools_enable
    AccountButton.DISABLE -> R.string.tools_disable
    AccountButton.CHOOSE -> R.string.tools_choose
}

package dev.mycroblog.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.model.NoticeChannel
import dev.mycroblog.core.model.NoticeDelivery
import dev.mycroblog.core.model.NoticeKind
import dev.mycroblog.core.model.NoticeRule
import dev.mycroblog.core.model.NoticeSender

/** What a notification is about, as the delivery settings group it. */
internal enum class NoticeGroup(@param:StringRes val label: Int) {
    POSTS(R.string.pref_notice_group_posts),
    PEOPLE(R.string.pref_notice_group_people),
    EVENTS(R.string.pref_notice_group_events),
    SERVER(R.string.pref_notice_group_server),
    STAFF(R.string.pref_notice_group_staff),
}

@Composable
internal fun DeliveryScreen(model: AccountToolsViewModel, up: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<NoticeKind?>(null) }
    SectionScreen(
        stringResource(R.string.tools_delivery),
        model.delivery,
        up,
        coveredBySheet = open != null,
    ) { rows, _ ->
        val groups = rows.groupBy { it.kind.group }
        for (group in NoticeGroup.entries) {
            val kinds = groups[group].orEmpty().sortedBy { it.kind }
            if (kinds.isEmpty()) continue
            item(key = group) { SectionHeader(stringResource(group.label)) }
            for (row in kinds) {
                item(key = row.kind) {
                    ValueRow(stringResource(row.kind.label), deliverySummary(row)) { open = row.kind }
                }
            }
        }
    }
    val state by model.delivery.uiState.collectAsStateWithLifecycle()
    state.value?.firstOrNull { it.kind == open }?.let { row ->
        DeliveryDialog(row, state, change = { channel, on -> model.deliver(row.kind, channel, on) }) {
            open = null
            model.delivery.acknowledge()
        }
    }
}

@Composable
private fun deliverySummary(row: NoticeDelivery): String {
    val on = row.channels.filterValues { it.on }.keys.map { stringResource(it.label) }
    return on.ifEmpty { listOf(stringResource(R.string.pref_off)) }.joinToString()
}

@Composable
private fun DeliveryDialog(
    row: NoticeDelivery,
    state: SectionState<List<NoticeDelivery>>,
    change: (NoticeChannel, Boolean) -> Unit,
    close: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(row.kind.label)) },
        text = {
            Column {
                for ((channel, switch) in row.channels) {
                    SwitchRow(
                        stringResource(channel.label),
                        switch.on,
                        supporting = if (switch.fixed) stringResource(R.string.pref_fixed) else null,
                        enabled = !switch.fixed,
                        busy = state.sending(row.kind to channel),
                    ) { change(channel, it) }
                }
                state.rejected?.let {
                    Text(
                        failureMessage(it),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.tools_done)) } },
    )
}

@Composable
internal fun NoticeRulesScreen(model: AccountToolsViewModel, up: () -> Unit) {
    SectionScreen(stringResource(R.string.tools_requests), model.rules, up) { rules, _ ->
        item { Note(stringResource(R.string.pref_rule_explain)) }
        for (sender in NoticeSender.entries) {
            item(key = sender) {
                ChoiceRow(
                    stringResource(sender.label),
                    NoticeRule.entries,
                    rules[sender],
                    { stringResource(it.label) },
                ) { model.setRule(sender, it) }
            }
        }
    }
}

private val NoticeChannel.label: Int
    @StringRes get() = when (this) {
        NoticeChannel.APP -> R.string.pref_channel_app
        NoticeChannel.EMAIL -> R.string.pref_channel_email
    }

private val NoticeRule.label: Int
    @StringRes get() = when (this) {
        NoticeRule.ACCEPT -> R.string.pref_accept
        NoticeRule.FILTER -> R.string.pref_filter
        NoticeRule.DROP -> R.string.pref_drop
    }

private val NoticeSender.label: Int
    @StringRes get() = when (this) {
        NoticeSender.NOT_FOLLOWING -> R.string.pref_following
        NoticeSender.NOT_FOLLOWER -> R.string.pref_follower
        NoticeSender.NEW_ACCOUNT -> R.string.pref_new
        NoticeSender.PRIVATE_MENTION -> R.string.pref_private
        NoticeSender.LIMITED_ACCOUNT -> R.string.pref_limited
    }

internal val NoticeKind.group: NoticeGroup
    get() = when (this) {
        NoticeKind.MENTION, NoticeKind.QUOTE, NoticeKind.BOOST, NoticeKind.FAVOURITE, NoticeKind.REACTION,
        NoticeKind.INTERACTION_REQUEST, NoticeKind.STATUS, NoticeKind.POLL_CLOSED,
        NoticeKind.SCHEDULED_STATUS_FAILED, NoticeKind.AUTO_DELETE_LIMIT,
        -> NoticeGroup.POSTS

        NoticeKind.FOLLOW, NoticeKind.FOLLOW_REQUEST, NoticeKind.FOLLOW_ACCEPTED, NoticeKind.ACCOUNT_MOVED,
        -> NoticeGroup.PEOPLE

        NoticeKind.EVENT, NoticeKind.VOICE -> NoticeGroup.EVENTS

        NoticeKind.ANNOUNCEMENT, NoticeKind.MODERATION, NoticeKind.SUPPORTER, NoticeKind.SERVICE_CLOSURE,
        -> NoticeGroup.SERVER

        NoticeKind.ADMIN_REPORT, NoticeKind.ADMIN_SIGN_UP, NoticeKind.ADMIN_APPEAL,
        NoticeKind.ADMIN_CUSTOM_EMOJI_REQUEST, NoticeKind.ADMIN_ACCOUNT_MOVED, NoticeKind.ADMIN_WEBHOOK_DISABLED,
        NoticeKind.ADMIN_HOOK_FAILING, NoticeKind.ADMIN_HOOK_APPEAL, NoticeKind.ADMIN_DOMAIN_LIST_FAILING,
        NoticeKind.ADMIN_SERVICE_CLOSURE_DUE, NoticeKind.ADMIN_ERROR_GROUP,
        -> NoticeGroup.STAFF
    }

private val NoticeKind.label: Int
    @StringRes get() = when (this) {
        NoticeKind.MENTION -> R.string.pref_notice_mention
        NoticeKind.QUOTE -> R.string.pref_notice_quote
        NoticeKind.BOOST -> R.string.pref_notice_boost
        NoticeKind.FAVOURITE -> R.string.pref_notice_favourite
        NoticeKind.REACTION -> R.string.pref_notice_reaction
        NoticeKind.INTERACTION_REQUEST -> R.string.pref_notice_interaction_request
        NoticeKind.STATUS -> R.string.pref_notice_status
        NoticeKind.POLL_CLOSED -> R.string.pref_notice_poll_closed
        NoticeKind.SCHEDULED_STATUS_FAILED -> R.string.pref_notice_scheduled_status_failed
        NoticeKind.AUTO_DELETE_LIMIT -> R.string.pref_notice_auto_delete_limit
        NoticeKind.FOLLOW -> R.string.pref_notice_follow
        NoticeKind.FOLLOW_REQUEST -> R.string.pref_notice_follow_request
        NoticeKind.FOLLOW_ACCEPTED -> R.string.pref_notice_follow_accepted
        NoticeKind.ACCOUNT_MOVED -> R.string.pref_notice_account_moved
        NoticeKind.EVENT -> R.string.pref_notice_event
        NoticeKind.VOICE -> R.string.pref_notice_voice
        NoticeKind.ANNOUNCEMENT -> R.string.pref_notice_announcement
        NoticeKind.MODERATION -> R.string.pref_notice_moderation
        NoticeKind.SUPPORTER -> R.string.pref_notice_supporter
        NoticeKind.SERVICE_CLOSURE -> R.string.pref_notice_service_closure
        NoticeKind.ADMIN_REPORT -> R.string.pref_notice_admin_report
        NoticeKind.ADMIN_SIGN_UP -> R.string.pref_notice_admin_sign_up
        NoticeKind.ADMIN_APPEAL -> R.string.pref_notice_admin_appeal
        NoticeKind.ADMIN_CUSTOM_EMOJI_REQUEST -> R.string.pref_notice_admin_custom_emoji_request
        NoticeKind.ADMIN_ACCOUNT_MOVED -> R.string.pref_notice_admin_account_moved
        NoticeKind.ADMIN_WEBHOOK_DISABLED -> R.string.pref_notice_admin_webhook_disabled
        NoticeKind.ADMIN_HOOK_FAILING -> R.string.pref_notice_admin_hook_failing
        NoticeKind.ADMIN_HOOK_APPEAL -> R.string.pref_notice_admin_hook_appeal
        NoticeKind.ADMIN_DOMAIN_LIST_FAILING -> R.string.pref_notice_admin_domain_list_failing
        NoticeKind.ADMIN_SERVICE_CLOSURE_DUE -> R.string.pref_notice_admin_service_closure_due
        NoticeKind.ADMIN_ERROR_GROUP -> R.string.pref_notice_admin_error_group
    }

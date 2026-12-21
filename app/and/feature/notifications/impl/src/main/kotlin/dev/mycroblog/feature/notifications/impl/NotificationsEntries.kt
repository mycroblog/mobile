package dev.mycroblog.feature.notifications.impl

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.LocalListDetailSceneScope
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.notifications.api.NotificationAccountKey
import dev.mycroblog.feature.notifications.api.NotificationNoticeKey
import dev.mycroblog.feature.notifications.api.NotificationsKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ModerationKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
import dev.mycroblog.feature.settings.api.AccountSectionKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.ServerDraftsKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun EntryProviderScope<NavKey>.notificationsEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    model: NotificationsViewModel,
    requestPush: (() -> Unit)?,
    openDetail: (NavKey) -> Unit,
) {
    val list = ListDetailSceneStrategy.listPane(detailPlaceholder = { ChooseNotification() })
    entry<NotificationsKey>(metadata = if (context != null) list else emptyMap()) { key ->
        if (context == null) {
            AccountRequired(stringResource(R.string.notifications_title), access(), onUp = navigateUp(key))
        } else {
            NotificationsScreen(context, model, navigateUp(key), requestPush, requests = {
                openDetail(ProfileFeedKey(it))
            }) { group ->
                if (group.unread.isNotEmpty()) model.read(context, group.unread)
                group.latest.destination(context)?.let(openDetail)
            }
        }
    }
    entry<NotificationNoticeKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        val up = navigateUp(key).takeUnless { LocalListDetailSceneScope.current != null }
        if (context == null) {
            AccountRequired(stringResource(R.string.notifications_title), access(), onUp = up)
        } else {
            NotificationNotice(context, key.id, model, up)
        }
    }
    entry<NotificationAccountKey>(metadata = ListDetailSceneStrategy.detailPane()) { key ->
        val besideList = LocalListDetailSceneScope.current != null
        val up = navigateUp(key).takeUnless { besideList }
        if (context == null) {
            AccountRequired(stringResource(R.string.notifications_account), access(), onUp = up)
        } else {
            NotificationAccount(context, key.accountId, model, up) { openDetail(AccountProfileKey(key.accountId)) }
        }
    }
}

/** List taps and system notifications have the same destinations and read semantics. */
fun NotificationsViewModel.open(context: ReaderContext, item: NotificationItem, openDetail: (NavKey) -> Unit) {
    if (!item.read) read(context, listOf(item.id))
    item.destination(context)?.let(openDetail)
}

internal fun NotificationItem.destination(context: ReaderContext): NavKey? {
    val viewer = context.accountId ?: return null
    return when (type) {
        "follow_request" -> ProfileFeedKey(SocialKind.FOLLOW_REQUESTS)

        "reply_request", "boost_request", "quote_request" -> ProfileFeedKey(SocialKind.INTERACTION_REQUESTS)

        "moderation_notice", "appeal_decided", "hook_appeal_decided" -> ModerationKey

        "report_resolved" -> ProfileFeedKey(SocialKind.REPORTS)

        "announcement" -> ProfileFeedKey(SocialKind.ANNOUNCEMENTS, details.announcementId.orEmpty())

        "custom_emoji_request_decided" -> AccountSectionKey("EMOJI_REQUESTS")

        "supporter_payment_failed", "supporter_subscription_ended", "supporter_plan_retired",
        "supporter_service_closure",
        -> AccountSectionKey("MEMBERSHIP")

        "scheduled_status_failed" -> details.draftId?.let { ComposeKey(context.origin, viewer, serverDraftId = it) }
            ?: ServerDraftsKey(context.origin, viewer)

        "account_moved", "admin_account_moved" -> (details.movedTo ?: account?.id)?.let(::AccountProfileKey)

        "relationships_severed", "auto_delete_limit", "service_closure" -> NotificationNoticeKey(id)

        else -> eventId?.let(::EventKey) ?: voiceRoomId?.let(::VoiceRoomKey)
            ?: post?.let { ThreadKey(context, it.post.id) }
            ?: account?.let { AccountProfileKey(it.id) }
    } ?: NotificationNoticeKey(id)
}

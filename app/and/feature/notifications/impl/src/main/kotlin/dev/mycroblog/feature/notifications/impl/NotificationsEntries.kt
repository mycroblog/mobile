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
import dev.mycroblog.feature.notifications.api.NotificationsKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.profile.api.ProfileFeedKey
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
                openDetail(ProfileFeedKey(SocialKind.NOTIFICATION_REQUESTS))
            }) { item ->
                model.open(context, item, openDetail)
            }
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
    if (!item.read) read(context, item.id)
    val post = item.post
    val actor = item.account
    item.eventId?.let {
        openDetail(EventKey(it))
        return
    }
    item.voiceRoomId?.let {
        openDetail(VoiceRoomKey(it))
        return
    }
    if (post != null) {
        openDetail(ThreadKey(context, post.post.id))
    } else if (actor != null) {
        openDetail(NotificationAccountKey(actor.id))
    }
}

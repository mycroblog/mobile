package dev.mycroblog.feature.notifications.impl

import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.PlaceholderScreen
import dev.mycroblog.feature.notifications.api.NotificationsKey

/**
 * The destinations of the notifications feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, and [access] how the shown context reaches them.
 */
fun EntryProviderScope<NavKey>.notificationsEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
) {
    entry<NotificationsKey> { key ->
        PlaceholderScreen(stringResource(R.string.notifications_title), access(), onUp = navigateUp(key))
    }
}

package dev.mycroblog.feature.messages.impl

import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.PlaceholderScreen
import dev.mycroblog.feature.messages.api.MessagesKey

/**
 * The destinations of the messages feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, and [access] how the shown context reaches them.
 */
fun EntryProviderScope<NavKey>.messagesEntries(navigateUp: (NavKey) -> (() -> Unit)?, access: () -> AccountAccess) {
    entry<MessagesKey> { key ->
        PlaceholderScreen(stringResource(R.string.messages_title), access(), onUp = navigateUp(key))
    }
}

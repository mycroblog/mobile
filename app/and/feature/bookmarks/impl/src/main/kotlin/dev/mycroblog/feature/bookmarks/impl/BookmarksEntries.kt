package dev.mycroblog.feature.bookmarks.impl

import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.PlaceholderScreen
import dev.mycroblog.feature.bookmarks.api.BookmarksKey

/**
 * The destinations of the bookmarks feature, for the app's NavDisplay. [navigateUp] says what the Up button
 * of the screen of a key does, or null when it has none, and [access] how the shown context reaches them.
 */
fun EntryProviderScope<NavKey>.bookmarksEntries(navigateUp: (NavKey) -> (() -> Unit)?, access: () -> AccountAccess) {
    entry<BookmarksKey> { key ->
        PlaceholderScreen(stringResource(R.string.bookmarks_title), access(), onUp = navigateUp(key))
    }
}

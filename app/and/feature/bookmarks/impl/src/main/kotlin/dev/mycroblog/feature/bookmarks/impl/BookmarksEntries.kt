package dev.mycroblog.feature.bookmarks.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.bookmarks.api.BookmarksKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

fun EntryProviderScope<NavKey>.bookmarksEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<BookmarksKey> { key ->
        val title = stringResource(R.string.bookmarks_title)
        val up = navigateUp(key)
        WithAccount(title, context, access, up) { reader, model ->
            var favourites by rememberSaveable { mutableStateOf(false) }
            val feed = SocialFeed(if (favourites) SocialKind.FAVOURITES else SocialKind.BOOKMARKS)
            SocialList(
                if (favourites) stringResource(R.string.bookmarks_favourites) else title,
                reader,
                feed,
                model,
                up,
                header = {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!favourites, { favourites = false }, label = { Text(title) })
                        FilterChip(favourites, {
                            favourites = true
                        }, label = { Text(stringResource(R.string.bookmarks_favourites)) })
                    }
                },
                open = { navigate(ThreadKey(reader, it)) },
                media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
            )
        }
    }
}

package dev.mycroblog.feature.bookmarks.impl

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.bookmarks.api.BookmarksKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

@OptIn(ExperimentalMaterial3Api::class)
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
            SocialList(
                title,
                reader,
                SocialFeed(if (favourites) SocialKind.FAVOURITES else SocialKind.BOOKMARKS),
                model,
                up,
                if (favourites) {
                    EmptyFeed(
                        stringResource(R.string.bookmarks_no_favourites),
                        Icons.Outlined.StarBorder,
                        stringResource(R.string.bookmarks_no_favourites_help),
                    )
                } else {
                    EmptyFeed(
                        stringResource(R.string.bookmarks_none),
                        Icons.Outlined.BookmarkBorder,
                        stringResource(R.string.bookmarks_none_help),
                    )
                },
                FeedRows(
                    open = { navigate(ThreadKey(reader, it)) },
                    media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
                ),
                below = {
                    PrimaryTabRow(if (favourites) 1 else 0) {
                        Tab(!favourites, { favourites = false }, text = { Text(title) })
                        Tab(
                            favourites,
                            { favourites = true },
                            text = { Text(stringResource(R.string.bookmarks_favourites)) },
                        )
                    }
                },
            )
        }
    }
}

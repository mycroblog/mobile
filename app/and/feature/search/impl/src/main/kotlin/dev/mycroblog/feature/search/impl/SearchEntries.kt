package dev.mycroblog.feature.search.impl

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.core.social.linkActions
import dev.mycroblog.feature.search.api.HashtagKey
import dev.mycroblog.feature.search.api.SearchKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

fun EntryProviderScope<NavKey>.searchEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<SearchKey> { key ->
        val up = navigateUp(key)
        WithAccount(stringResource(R.string.search_title), context, access, up) { reader, model ->
            SearchScreen(reader, model, up, navigate)
        }
    }
    entry<HashtagKey> { key ->
        val up = navigateUp(key)
        WithAccount("#${key.name}", context, access, up) { reader, model ->
            HashtagScreen(key.name, reader, model, up, navigate)
        }
    }
}

@Composable
private fun HashtagScreen(
    name: String,
    reader: ReaderContext,
    model: SocialViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    val followed = SocialFeed(SocialKind.FOLLOWED_TAGS, name)
    val tags by remember(reader, followed) { model.observe(reader, followed) }
        .collectAsStateWithLifecycle(SocialPage())
    LaunchedEffect(reader, followed) { model.open(reader, followed, place = "tag") }
    val load = remember(reader, followed) { model.load(reader, followed) }
    val tag = tags.tools.firstOrNull()?.details as? CommunityDetails.Hashtag
    SocialList(
        "#$name",
        reader,
        SocialFeed(SocialKind.HASHTAG, name),
        model,
        up,
        EmptyFeed(stringResource(R.string.search_no_tagged, name), Icons.Outlined.Tag),
        FeedRows(
            open = { navigate(ThreadKey(reader, it)) },
            media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
        ),
        actions = {
            if (tag != null) {
                val change = {
                    model.manage(reader, followed, CommunityAction.Hashtag(tag.name, !tag.following))
                }
                val changing = model.sending(reader, "#${tag.name}")
                if (tag.following) {
                    OutlinedButton(change, Modifier.padding(end = 4.dp), enabled = !changing) {
                        Text(stringResource(R.string.search_unfollow))
                    }
                } else {
                    FilledTonalButton(change, Modifier.padding(end = 4.dp), enabled = !changing) {
                        Text(stringResource(R.string.search_follow))
                    }
                }
                OverflowMenu(linkActions(tag.url))
            }
        },
        below = {
            load.failure?.let { if (tag == null) FailureBanner(it, { model.refresh(reader, followed, false) }) }
        },
    )
}

package dev.mycroblog.feature.search.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.profile.api.AccountProfileKey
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
        val title = stringResource(R.string.search_title)
        val up = navigateUp(key)
        WithAccount(title, context, access, up) { reader, model ->
            var query by rememberSaveable { mutableStateOf("") }
            var submitted by rememberSaveable { mutableStateOf("") }
            var tab by rememberSaveable { mutableStateOf(SocialKind.ACCOUNTS) }
            LaunchedEffect(reader) { model.checkSearch(reader) }
            val current = if (tab == SocialKind.POSTS && !model.searchable) SocialKind.ACCOUNTS else tab
            val feed = submitted.takeIf { it.isNotBlank() }?.let { SocialFeed(current, it) }
            fun search() {
                if (submitted == query.trim()) model.load(reader, feed) else submitted = query.trim()
            }
            SocialList(
                title, reader, feed, model, up,
                header = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        label = { Text(title) },
                        singleLine = true,
                        trailingIcon = { TextButton(onClick = ::search, enabled = query.isNotBlank()) { Text(title) } },
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    )
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tabs = buildList {
                            add(SocialKind.ACCOUNTS to R.string.search_accounts)
                            if (model.searchable) add(SocialKind.POSTS to R.string.search_posts)
                            add(SocialKind.TAGS to R.string.search_tags)
                        }
                        for ((kind, label) in tabs) {
                            FilterChip(
                                selected = kind == current,
                                onClick = {
                                    tab = kind
                                    submitted = query.trim()
                                },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                },
                person = { navigate(AccountProfileKey(it)) },
                hashtag = { navigate(HashtagKey(it)) },
                open = { navigate(ThreadKey(reader, it)) },
                media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
            )
        }
    }
    entry<HashtagKey> { key ->
        val title = "#${key.name}"
        val up = navigateUp(key)
        WithAccount(title, context, access, up) { reader, model ->
            val followed = SocialFeed(SocialKind.FOLLOWED_TAGS)
            val tags by remember(reader) { model.observe(reader, followed) }.collectAsStateWithLifecycle(SocialPage())
            LaunchedEffect(reader) { model.refreshTags(reader) }
            val following = tags.tools.any {
                (it.details as? CommunityDetails.Hashtag)?.name?.equals(key.name, true) == true
            }
            SocialList(
                title,
                reader,
                SocialFeed(SocialKind.HASHTAG, key.name),
                model,
                up,
                header = {
                    if (tags.loaded) {
                        TextButton(enabled = !model.writing, onClick = {
                            model.manage(reader, followed, CommunityAction.Hashtag(key.name, !following))
                        }) { Text(stringResource(if (following) R.string.search_unfollow else R.string.search_follow)) }
                    }
                },
                open = { navigate(ThreadKey(reader, it)) },
                media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
            )
        }
    }
}

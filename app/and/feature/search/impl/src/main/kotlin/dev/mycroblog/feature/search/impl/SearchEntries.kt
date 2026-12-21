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
            var resolve by rememberSaveable { mutableStateOf(false) }
            var tab by rememberSaveable { mutableStateOf(SocialKind.ACCOUNTS) }
            LaunchedEffect(reader) { model.checkSearch(reader) }
            val current = if (tab == SocialKind.POSTS && !model.options.posts) SocialKind.ACCOUNTS else tab
            LaunchedEffect(query, current, resolve) {
                if (!resolve && query.trim() != submitted) {
                    if (query.isNotBlank()) kotlinx.coroutines.delay(350)
                    submitted = query.trim()
                }
            }
            val feed = when {
                current == SocialKind.ACCOUNTS && (submitted.isNotBlank() || model.options.suggestions) ->
                    SocialFeed(SocialKind.SEARCH_ACCOUNTS, submitted, resolve = resolve && model.options.remoteFollows)

                submitted.isNotBlank() -> SocialFeed(current, submitted)

                else -> null
            }
            fun search() {
                if (submitted == query.trim() && resolve) model.load(reader, feed)
                submitted = query.trim()
                resolve = true
            }
            SocialList(
                title, reader, feed, model, up,
                header = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            resolve = false
                        },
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
                            if (model.options.posts) add(SocialKind.POSTS to R.string.search_posts)
                            add(SocialKind.TAGS to R.string.search_tags)
                        }
                        for ((kind, label) in tabs) {
                            FilterChip(
                                selected = kind == current,
                                onClick = {
                                    resolve = false
                                    tab = kind
                                    submitted = query.trim()
                                },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                    if (feed?.kind == SocialKind.SEARCH_ACCOUNTS && submitted.isEmpty()) {
                        Text(stringResource(R.string.search_suggestions), Modifier.padding(horizontal = 16.dp))
                    }
                },
                personAction = { account, relation ->
                    val remote = account.handle.orEmpty().count { it == '@' } > 1
                    if (relation != null && !relation.following && !relation.requested && !relation.blocking &&
                        (!remote || model.options.remoteFollows)
                    ) {
                        TextButton(enabled = !model.writing, onClick = {
                            model.act(
                                reader,
                                dev.mycroblog.core.model.SocialAction(
                                    dev.mycroblog.core.model.ActionKind.FOLLOW,
                                    account.id,
                                ),
                            )
                        }) { Text(stringResource(R.string.search_follow_account)) }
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
            val followed = SocialFeed(SocialKind.FOLLOWED_TAGS, key.name)
            val tags by remember(reader, followed) {
                model.observe(reader, followed)
            }.collectAsStateWithLifecycle(SocialPage())
            var failed by remember { mutableStateOf<dev.mycroblog.core.model.TimelineFailure?>(null) }
            var refresh by remember { mutableStateOf(false) }
            LaunchedEffect(reader, followed, refresh) {
                failed = (model.search(reader, followed) as? dev.mycroblog.core.model.TimelineLoad.Failed)?.failure
            }
            val tag = tags.tools.firstOrNull()?.details as? CommunityDetails.Hashtag
            SocialList(
                title,
                reader,
                SocialFeed(SocialKind.HASHTAG, key.name),
                model,
                up,
                header = {
                    if (failed != null) {
                        dev.mycroblog.core.social.SocialError(failed)
                        TextButton(onClick = { refresh = !refresh }) { Text(stringResource(R.string.search_reload)) }
                    }
                    if (tag != null) {
                        androidx.compose.foundation.layout.FlowRow {
                            TextButton(enabled = !model.writing, onClick = {
                                model.manage(reader, followed, CommunityAction.Hashtag(tag.name, !tag.following))
                            }) {
                                val action = if (tag.following) R.string.search_unfollow else R.string.search_follow
                                Text(stringResource(action))
                            }
                            tag.url?.let { dev.mycroblog.core.social.ShareLink(it) }
                        }
                    }
                },
                open = { navigate(ThreadKey(reader, it)) },
                media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
            )
        }
    }
}

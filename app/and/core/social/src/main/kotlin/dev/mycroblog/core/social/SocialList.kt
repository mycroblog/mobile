package dev.mycroblog.core.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelinePost

@Composable
fun WithAccount(
    title: String,
    context: ReaderContext?,
    access: () -> AccountAccess,
    up: (() -> Unit)?,
    content: @Composable (ReaderContext, SocialViewModel) -> Unit,
) {
    if (context == null) {
        AccountRequired(title, access(), onUp = up)
    } else {
        content(context, hiltViewModel())
    }
}

fun List<ContentRun>.plain(): String = joinToString("") {
    when (it) {
        is TextRun -> it.text
        is EmojiRun -> ":${it.shortcode}:"
    }
}

@Composable
fun AccountRow(account: Account, trailing: (@Composable () -> Unit)? = null, select: (() -> Unit)? = null) {
    ListItem(
        modifier = if (select == null) Modifier else Modifier.clickable(onClick = select),
        content = { Text(account.displayName.plain()) },
        supportingContent = { account.handle?.let { Text(it) } },
        trailingContent = trailing,
        leadingContent = {
            account.avatar?.let { MotionImage(it, null, Modifier.size(48.dp).clip(CircleShape)) }
        },
    )
}

@Composable
fun SocialError(failure: TimelineFailure?) {
    if (failure == null) return
    val message = when (failure) {
        is TimelineFailure.Problem -> failure.title
        TimelineFailure.NoAnswer -> stringResource(R.string.social_network)
        is TimelineFailure.RateLimited -> stringResource(R.string.social_limited)
        TimelineFailure.NotOffered -> stringResource(R.string.social_gone)
        TimelineFailure.Unexpected -> stringResource(R.string.social_failed)
    }
    Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
}

@Composable
fun SocialPost(
    item: TimelinePost,
    open: (String) -> Unit,
    media: (String, Int) -> Unit,
    context: ReaderContext? = null,
    showDivider: Boolean = true,
) {
    var content by rememberSaveable(item.id) { mutableStateOf(false) }
    var sensitive by rememberSaveable(item.id) { mutableStateOf(false) }
    FeedPost(
        item, context, content, { content = !content }, sensitive, { sensitive = !sensitive }, open, media, showDivider,
    )
}

@Composable
fun FeedPost(
    item: TimelinePost,
    context: ReaderContext?,
    contentOpen: Boolean,
    onToggleContent: () -> Unit,
    mediaShown: Boolean,
    onToggleMedia: () -> Unit,
    open: (String) -> Unit,
    media: (String, Int) -> Unit,
    showDivider: Boolean = true,
) {
    val actions = LocalReaderActions.current
    val controls: (@Composable () -> Unit)? =
        if (actions != null && context?.accountId != null && actions.account?.context == context &&
            actions.account?.needsSignIn == false
        ) {
            {
                InlineActions(
                    context,
                    item.post,
                    onQuote = { actions.quote(item.post) },
                    onReply = { actions.compose(item.post.id) },
                )
            }
        } else {
            null
        }
    // The row that offers the actions also votes, with the same model.
    val model = if (controls == null) null else hiltViewModel<SocialViewModel>()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        PostItem(
            item, contentOpen, onToggleContent, mediaShown, onToggleMedia,
            modifier = Modifier.widthIn(max = 600.dp),
            onOpen = { open(item.post.id) },
            onOpenMedia = { media(item.post.id, it) },
            onOpenQuote = open,
            onProfile = if (controls != null && actions != null) {
                { actions.profile(item.post.accountId) }
            } else {
                null
            },
            inlineActions = controls,
            onVote = if (model == null || context == null || item.post.accountId == context.accountId) {
                null
            } else {
                { choices -> model.vote(context, item.post, choices) }
            },
            onOpenVoice = actions?.voice?.takeIf { controls != null },
        )
    }
    if (showDivider) HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SocialList(
    title: String,
    context: ReaderContext,
    feed: SocialFeed?,
    model: SocialViewModel,
    up: (() -> Unit)?,
    header: @Composable () -> Unit = {},
    profile: @Composable (SocialProfile) -> Unit = {},
    message: @Composable (SocialMessage) -> Unit = {},
    open: (String) -> Unit = {},
    media: (String, Int) -> Unit = { _, _ -> },
    person: (String) -> Unit = {},
    personAction: (@Composable (Account, dev.mycroblog.core.model.SocialRelation?) -> Unit)? = null,
    hashtag: (String) -> Unit = {},
    tool: @Composable (CommunityItem) -> Unit = {},
    titleAction: @Composable () -> Unit = {},
) {
    LaunchedEffect(context, feed) { model.open(context, feed) }
    val page = key(context, feed) {
        if (feed == null) {
            SocialPage()
        } else {
            val flow = remember { model.observe(context, feed) }
            flow.collectAsStateWithLifecycle(SocialPage()).value
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        page.profile?.account?.handle ?: title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = { titleAction() },
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            header()
            SocialError(model.writeFailure)
            if (feed == null) return@Column
            key(context, feed) {
                if (model.loading && !page.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                PullToRefreshBox(
                    isRefreshing = model.loading && page.loaded,
                    onRefresh = { model.load(context, feed) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val list = rememberTabListState()
                    LazyColumn(Modifier.fillMaxSize(), state = list) {
                        if (model.failure != null) {
                            item {
                                SocialError(model.failure)
                                TextButton(onClick = { model.load(context, feed) }) {
                                    Text(stringResource(R.string.social_retry))
                                }
                            }
                        }
                        page.profile?.let { item { profile(it) } }
                        if (page.empty && page.loaded && model.failure == null) {
                            item { Text(stringResource(R.string.social_empty), Modifier.padding(24.dp)) }
                        }
                        items(page.accounts, key = { it.id }) { item ->
                            AccountRow(item, trailing = {
                                personAction?.invoke(item, page.relationships[item.id])
                            }) { person(item.id) }
                        }
                        items(page.tags, key = { it.name }) { tag ->
                            ListItem(
                                modifier = Modifier.clickable { hashtag(tag.name) },
                                content = { Text("#${tag.name}") },
                                supportingContent = {
                                    Text(
                                        pluralStringResource(
                                            R.plurals.social_tag_count,
                                            tag.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                                            tag.count,
                                        ),
                                    )
                                },
                            )
                        }
                        items(page.tools, key = { it.id }) { tool(it) }
                        items(page.messages, key = { it.id }) { message(it) }
                        items(page.posts, key = { it.id }) {
                            if (it.id in page.pinnedIds) {
                                Text(stringResource(R.string.social_pinned), Modifier.padding(horizontal = 16.dp))
                            }
                            SocialPost(it, open, media, context)
                        }
                        if (page.hasOlder) {
                            item {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                    TextButton(
                                        enabled = !model.loading,
                                        onClick = { model.load(context, feed, older = true) },
                                    ) { Text(stringResource(R.string.social_more)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

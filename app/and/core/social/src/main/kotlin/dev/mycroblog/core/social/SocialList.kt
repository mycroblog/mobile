package dev.mycroblog.core.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.ReadingPlace
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.compactPosts
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.CommunityItem
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.SocialRelation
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
    PersonRow(account, trailing = trailing, onClick = select)
}

@Composable
fun SocialError(failure: TimelineFailure?) {
    if (failure == null) return
    Text(failureMessage(failure), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
}

/** A post of a list. What the reader opens of it stays open on every other screen. */
@Composable
fun SocialPost(
    item: TimelinePost,
    open: (String) -> Unit,
    media: (String, Int) -> Unit,
    context: ReaderContext,
    showDivider: Boolean = true,
    actions: Boolean = true,
    model: SocialViewModel = hiltViewModel(),
) {
    val id = item.post.id
    val states = model.postStates(context).collectAsStateWithLifecycle()
    // Only what is opened of this post draws it again.
    val state by remember(states, id) { derivedStateOf { states.value[id] ?: PostState() } }
    FeedPost(
        item,
        context,
        state.contentOpen,
        { model.setPostState(context, id, state.copy(contentOpen = !state.contentOpen)) },
        state.mediaShown,
        { model.setPostState(context, id, state.copy(mediaShown = !state.mediaShown)) },
        open,
        media,
        showDivider,
        actions,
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
    offersActions: Boolean = true,
) {
    val actions = LocalReaderActions.current.takeIf { offersActions }
    val compact = compactPosts
    val offered = actions != null && context?.accountId != null && actions.account?.context == context &&
        actions.account?.needsSignIn == false
    val menu = if (offered) postMenu(context, item, contentOpen) else null
    val controls: (@Composable () -> Unit)? =
        if (offered) {
            {
                InlineActions(
                    context,
                    item.post,
                    onQuote = { actions.quote(item.post) },
                    onReply = { actions.compose(item.post.id) },
                    menu = menu,
                    compact = compact,
                )
            }
        } else {
            null
        }
    // The row that offers the actions also votes, with the same model.
    val model = if (controls == null) null else hiltViewModel<SocialViewModel>()
    // A compact row offers with a swipe what its row of actions would.
    val swipe = if (compact && offered && model != null) {
        postSwipe(
            context,
            item.post,
            onQuote = { actions.quote(item.post) },
            onReply = { actions.compose(item.post.id) },
            model = model,
            menu = menu,
        )
    } else {
        null
    }
    Column {
        PostItem(
            item, contentOpen, onToggleContent, mediaShown, onToggleMedia,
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
            onOpenLink = if (controls != null && actions != null) actions::open else null,
            compact = compact,
            swipe = swipe,
        )
    }
    if (showDivider) HorizontalDivider()
}

/** What a screen says when its feed holds nothing, and the way on when there is one. */
class EmptyFeed(
    val title: String,
    val icon: ImageVector,
    val message: String? = null,
    val action: String? = null,
    val onAction: () -> Unit = {},
)

/** How the entries of a feed are shown, by their kind. A feed has only some of them. */
class FeedRows(
    val open: (String) -> Unit = {},
    val media: (String, Int) -> Unit = { _, _ -> },
    val person: (String) -> Unit = {},
    val personAction: (@Composable (Account, SocialRelation?) -> Unit)? = null,
    val hashtag: (String) -> Unit = {},
    val tool: @Composable (CommunityItem) -> Unit = {},
    val message: @Composable (SocialMessage) -> Unit = {},
)

/** A screen of one feed of the account: its bar, what stays [below] it, and the feed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SocialList(
    title: String,
    context: ReaderContext,
    feed: SocialFeed,
    model: SocialViewModel,
    up: (() -> Unit)?,
    empty: EmptyFeed,
    rows: FeedRows,
    actions: @Composable RowScope.() -> Unit = {},
    below: @Composable () -> Unit = {},
    floatingActionButton: (@Composable () -> Unit)? = null,
    header: (LazyListScope.() -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = actions,
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            )
        },
        floatingActionButton = { floatingActionButton?.invoke() },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.readingColumn()) { below() }
            FeedPane(
                context,
                feed,
                model,
                empty,
                rows,
                // The last row can be scrolled clear of the button.
                contentPadding = PaddingValues(bottom = if (floatingActionButton == null) 0.dp else 88.dp),
                header = header,
            )
        }
    }
}

/** The entries of [feed]. Each kind of feed that a screen switches between keeps its own reading position. */
@Composable
fun FeedPane(
    context: ReaderContext,
    feed: SocialFeed,
    model: SocialViewModel,
    empty: EmptyFeed,
    rows: FeedRows,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    header: (LazyListScope.() -> Unit)? = null,
) {
    rememberSaveableStateHolder().SaveableStateProvider(feed.kind) {
        key(context, feed) {
            FeedPane(context, feed, model, empty, rows, rememberTabListState(), modifier, contentPadding, header)
        }
    }
}

/**
 * The entries of [feed] below the [header] items. Without entries it says why in their place: they are on their way,
 * they could not be read, or there are none.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedPane(
    context: ReaderContext,
    feed: SocialFeed,
    model: SocialViewModel,
    empty: EmptyFeed,
    rows: FeedRows,
    list: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    header: (LazyListScope.() -> Unit)? = null,
    onRefresh: () -> Unit = { model.refresh(context, feed) },
) {
    LaunchedEffect(context, feed) { model.open(context, feed) }
    val load = remember(context, feed) { model.load(context, feed) }
    val flow = remember(context, feed) { model.observe(context, feed) }
    val stored by flow.collectAsStateWithLifecycle()
    val scrolled by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 1 } }
    // A list without its entries would lose the place it comes back to. A header has nothing to lose at its start.
    if (stored == null && (header == null || scrolled)) return
    val page = stored ?: SocialPage()
    val failure = load.failure
    LoadOlderAtEnd(
        list,
        canLoad = page.hasOlder && !load.loading && !load.loadingOlder && load.olderFailure == null,
    ) { model.loadOlder(context, feed) }
    ReadingPlace(list) { model.reading(context, feed, it) }
    Column(modifier.fillMaxSize()) {
        if (failure != null && !page.empty) FailureBanner(failure, onRetry = { model.refresh(context, feed, false) })
        PullToRefreshBox(isRefreshing = load.refreshing, onRefresh = onRefresh, modifier = Modifier.weight(1f)) {
            ReadingList(Modifier.fillMaxSize(), state = list, contentPadding = contentPadding) {
                header?.invoke(this)
                // A page that the server filtered to nothing goes on to the next one.
                if (page.empty && !(page.loaded && page.hasOlder && failure == null)) {
                    item(key = "state") {
                        Box(Modifier.fillParentMaxHeight(if (header == null) 1f else HEADED_STATE).fillMaxWidth()) {
                            when {
                                failure != null -> FailureState(failure, { model.refresh(context, feed, false) })

                                !page.loaded -> LoadingState()

                                else -> StateMessage(
                                    empty.title,
                                    icon = empty.icon,
                                    message = empty.message,
                                    action = empty.action,
                                    onAction = empty.onAction,
                                )
                            }
                        }
                    }
                }
                entries(context, page, model, rows)
                pageFooter(load.loadingOlder, load.olderFailure) { model.loadOlder(context, feed) }
            }
        }
    }
}

/** The height of a state's message under a header, as a part of the list's. */
private const val HEADED_STATE = 0.6f

private fun LazyListScope.entries(context: ReaderContext, page: SocialPage, model: SocialViewModel, rows: FeedRows) {
    items(page.accounts, key = { it.id }, contentType = { "account" }) { account ->
        Column {
            PersonRow(
                account,
                trailing = rows.personAction?.let { action -> { action(account, page.relationships[account.id]) } },
            ) { rows.person(account.id) }
            FollowFailure(context, account.id, model, Modifier.padding(horizontal = 16.dp))
        }
    }
    items(page.tags, key = { it.name }, contentType = { "tag" }) { tag ->
        HashtagRow(tag.name, tag.count) { rows.hashtag(tag.name) }
    }
    items(page.tools, key = { it.id }, contentType = { it.details::class }) { rows.tool(it) }
    items(page.messages, key = { it.id }, contentType = { "message" }) { rows.message(it) }
    items(page.posts, key = { it.id }, contentType = { "post" }) { post ->
        if (post.id in page.pinnedIds) PinnedLabel()
        SocialPost(post, rows.open, rows.media, context, model = model)
    }
}

/** A hashtag of a list, which opens on a tap. */
@Composable
fun HashtagRow(
    name: String,
    count: Long?,
    modifier: Modifier = Modifier,
    more: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val posts = count?.let {
        pluralStringResource(R.plurals.social_tag_count, it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it)
    }
    val details = listOfNotNull(posts, more).joinToString(" · ")
    ListItem(
        modifier = modifier.clickable(onClick = onClick),
        leadingContent = { Icon(Icons.Outlined.Tag, null) },
        content = { Text("#$name") },
        supportingContent = if (details.isEmpty()) null else ({ Text(details) }),
        trailingContent = trailing,
    )
}

@Composable
private fun PinnedLabel() {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(Icons.Filled.PushPin, null, Modifier.size(16.dp), tint = color)
        Text(
            stringResource(R.string.social_pinned),
            Modifier.padding(start = 8.dp),
            color = color,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

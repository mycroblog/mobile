package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.mycroblog.core.designsystem.ComposeButton
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.LocalRowDialogs
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OnTabReselected
import dev.mycroblog.core.designsystem.ReaderControls
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.ReadingPlace
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.social.FeedPost
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

/** A public timeline's screen with its ViewModel. */
@Composable
internal fun PublicTimelineRoute(
    title: String,
    viewModel: PublicTimelineViewModel,
    onUp: (() -> Unit)?,
    onOpenThread: (ThreadKey) -> Unit,
    onCompose: (ComposeKey) -> Unit,
    onOpenMedia: (MediaViewerKey) -> Unit,
    subtitle: String? = null,
    onTag: ((String) -> Unit)? = null,
    onLanguages: () -> Unit = {},
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, viewModel) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.observe() }
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val options = dev.mycroblog.core.designsystem.LocalReaderOptions.current
    val context = uiState.context
    val accepted = remember(uiState, options) {
        val posts = uiState.posts.filter { options.accepts(it.post.language) }
        val pulled = uiState.pulled?.run { copy(read = read.filter { options.accepts(it.post.language) }) }
        uiState.copy(posts = posts, hidden = uiState.posts.size - posts.size, pulled = pulled)
    }
    PublicTimelineScreen(
        title = title,
        compose = {
            context?.accountId?.let { id ->
                ComposeButton { onCompose(ComposeKey(context.origin, id)) }
            }
        },
        pending = { if (context?.accountId != null) Outbox(context, edit = onCompose) },
        subtitle = subtitle,
        onTag = onTag,
        uiState = accepted,
        onReload = viewModel::reload,
        onLanguages = onLanguages,
        onRefresh = viewModel::pull,
        onPulled = viewModel::onPulled,
        onLoadOlder = viewModel::loadOlder,
        onRetryOlder = viewModel::retryOlder,
        onPositionRestored = viewModel::onPositionRestored,
        onScrolled = viewModel::savePosition,
        onReading = viewModel::reading,
        onToggleContent = viewModel::toggleContent,
        onToggleMedia = viewModel::toggleMedia,
        onUp = onUp,
        // A boost opens the boosted post.
        onOpenQuote = { id -> context?.let { onOpenThread(ThreadKey(it, id)) } },
        onOpenPost = { post -> context?.let { onOpenThread(ThreadKey(it, post.post.id)) } },
        onOpenMedia = { post, index -> context?.let { onOpenMedia(MediaViewerKey(it, post.post.id, index)) } },
    )
}

/**
 * A public timeline: its posts, pull to refresh, older posts at the end of the list, and its loading, empty and error
 * states. It holds no state but the list's scroll, which it restores once from [PublicTimelineUiState.restore] and
 * reports with [onScrolled]. A tap on a post opens its thread ([onOpenPost]), and on a medium its media full screen
 * ([onOpenMedia]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PublicTimelineScreen(
    title: String,
    uiState: PublicTimelineUiState,
    onRefresh: () -> Unit,
    onLoadOlder: () -> Unit,
    onRetryOlder: () -> Unit,
    onPositionRestored: () -> Unit,
    onScrolled: (anchorId: String, offset: Int) -> Unit,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
    compose: @Composable () -> Unit = {},
    pending: @Composable () -> Unit = {},
    onUp: (() -> Unit)? = null,
    onOpenPost: (TimelinePost) -> Unit = {},
    onOpenQuote: (String) -> Unit = {},
    onOpenMedia: (TimelinePost, Int) -> Unit = { _, _ -> },
    subtitle: String? = null,
    onTag: ((String) -> Unit)? = null,
    onReload: () -> Unit = {},
    onLanguages: () -> Unit = {},
    onReading: (List<String>) -> Unit = {},
    onPulled: () -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    val refreshFailure = uiState.refreshFailure?.takeIf { uiState.posts.isNotEmpty() }
    if (refreshFailure != null) {
        val message = failureMessage(refreshFailure)
        val retry = stringResource(R.string.timeline_retry).takeUnless { uiState.rateLimited }
        LaunchedEffect(refreshFailure) {
            val result = snackbar.showSnackbar(message, retry, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) onRefresh()
        }
    }
    val pages = remember(uiState.context) { OlderPages() }
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = compose,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(title)
                            (subtitle ?: uiState.server?.host)?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        if (onUp != null) NavigateUpButton(onClick = onUp) else ReaderControls()
                    },
                    actions = { if (onUp != null) ReaderControls() },
                )
                Column(Modifier.readingColumn()) { pending() }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                uiState.initialLoading && uiState.hidden == 0 -> LoadingState()

                uiState.posts.isEmpty() && uiState.hidden == 0 && uiState.refreshFailure != null -> StateMessage(
                    failureMessage(uiState.refreshFailure),
                    action = stringResource(R.string.timeline_retry),
                    actionEnabled = !uiState.rateLimited,
                    onAction = onRefresh,
                )

                else -> PullToRefreshBox(
                    isRefreshing = uiState.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (uiState.posts.isEmpty() && uiState.hidden > 0) {
                        FilteredOut(uiState, pages, onLoadOlder, onRetryOlder, onLanguages)
                    } else if (uiState.empty && !uiState.hasOlder) {
                        StateMessage(stringResource(R.string.timeline_empty))
                    } else {
                        Posts(
                            uiState,
                            pages,
                            onLoadOlder,
                            onRetryOlder,
                            onReload,
                            onPositionRestored,
                            onScrolled,
                            onReading,
                            onPulled,
                            onToggleContent,
                            onToggleMedia,
                            onOpenPost,
                            onOpenQuote,
                            onOpenMedia,
                            onTag,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun Posts(
    uiState: PublicTimelineUiState,
    pages: OlderPages,
    onLoadOlder: () -> Unit,
    onRetryOlder: () -> Unit,
    onReload: () -> Unit,
    onPositionRestored: () -> Unit,
    onScrolled: (String, Int) -> Unit,
    onReading: (List<String>) -> Unit,
    onPulled: () -> Unit,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    onOpenPost: (TimelinePost) -> Unit,
    onOpenQuote: (String) -> Unit,
    onOpenMedia: (TimelinePost, Int) -> Unit,
    onTag: ((String) -> Unit)?,
) {
    val listState = rememberLazyListState()
    val auto = dev.mycroblog.core.designsystem.LocalReaderOptions.current.autoInsert
    val first = uiState.posts.firstOrNull()?.id
    // Kept with the scroll of the list, so that the posts held back stay so on coming back.
    var presented by rememberSaveable(uiState.context, auto) { mutableStateOf(first) }
    val waiting = uiState.posts.indexOfFirst { it.id == presented }.coerceAtLeast(0)
    val visible = if (auto) uiState else uiState.copy(posts = uiState.posts.drop(waiting))
    val atTop by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
    }
    // Read here, so that the button goes away as soon as the reader scrolls to the newest post.
    val reached by remember(listState, first) { derivedStateOf { listState.topKey() == first } }
    val seen = waiting == 0 || reached
    // A list that scrolls would take the row of an open menu or picker away.
    val busy = LocalRowDialogs.current?.busy == true
    SideEffect {
        if (seen) presented = first
        if (!seen && auto && !busy && atTop && uiState.positionReady && !listState.isScrollInProgress) {
            listState.requestScrollToItem(0)
            presented = first
        }
    }
    fun showNewest() {
        presented = first
        onPositionRestored()
        listState.requestScrollToItem(0)
        first?.let { onScrolled(it, 0) }
    }
    OnTabReselected { showNewest() }
    val scrolling = listState.isScrollInProgress
    LaunchedEffect(uiState.pulled, uiState.posts, scrolling, busy) {
        val pulled = uiState.pulled ?: return@LaunchedEffect
        val newest = pulled.read.firstOrNull()?.id
        val held = newest == null || uiState.posts.any { it.id == newest }
        if (!held || scrolling || busy) return@LaunchedEffect
        if (listState.staysAtTop(visible.posts, pulled.before)) showNewest()
        onPulled()
    }
    RestorePosition(visible, listState, onPositionRestored)
    ReadingPlace(listState, onReading)
    // The position is saved as the post at the top and the offset from it, once the list stops moving.
    LaunchedEffect(listState) {
        snapshotFlow {
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
            val id = item?.key as? String
            if (listState.isScrollInProgress || id == null || id == FOOTER_KEY) {
                null
            } else {
                id to listState.firstVisibleItemScrollOffset
            }
        }
            .distinctUntilChanged()
            .debounce(SAVE_DELAY_MILLIS)
            .collect { position -> position?.let { (id, offset) -> onScrolled(id, offset) } }
    }
    // The next older page loads as the reader nears the end of the list.
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            last >= listState.layoutInfo.totalItemsCount - OLDER_THRESHOLD
        }
    }
    LoadOlder(uiState, pages, nearEnd, onLoadOlder)
    Box(Modifier.fillMaxSize()) {
        ReadingList(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = if (uiState.context?.accountId != null) 88.dp else 0.dp),
        ) {
            items(visible.posts, key = { it.id }, contentType = { "post" }) { post ->
                Column {
                    if (onTag != null && post.post.filterLabel == null && post.post.followedTags.isNotEmpty()) {
                        FollowedTags(post.post.followedTags, onTag)
                    }
                    FeedPost(
                        item = post,
                        context = uiState.context,
                        contentOpen = post.post.id in uiState.openContent,
                        onToggleContent = { onToggleContent(post.post.id) },
                        mediaShown = post.post.id in uiState.shownMedia,
                        onToggleMedia = { onToggleMedia(post.post.id) },
                        open = { id -> if (id == post.post.id) onOpenPost(post) else onOpenQuote(id) },
                        media = { _, index -> onOpenMedia(post, index) },
                    )
                }
            }
            item(key = FOOTER_KEY, contentType = "footer") {
                Footer(uiState, pages, onRetryOlder, onLoadOlder, onReload)
            }
        }
        if (waiting > 0) {
            FilledTonalButton(::showNewest, Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                Icon(Icons.Outlined.ArrowUpward, null, Modifier.size(18.dp))
                Text(
                    pluralStringResource(R.plurals.timeline_new_posts, waiting, waiting),
                    Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/** The key of the row at the top, as last laid out. */
private fun LazyListState.topKey(): Any? =
    layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }?.key

/**
 * Whether the reader has not left the top since the posts [before] were all there were: the posts that arrived push the
 * first one down, which leaves the reader at the start of it.
 */
private fun LazyListState.staysAtTop(posts: List<TimelinePost>, before: Set<String>): Boolean {
    val top = posts.indexOfFirst { it.id == topKey() }
    if (top < 0 || posts.take(top).any { it.id in before }) return false
    return posts[top].id !in before || firstVisibleItemScrollOffset == 0
}

/** Asks for the next page while one is due. Every answer and every change of what is shown asks the question again. */
@Composable
private fun LoadOlder(uiState: PublicTimelineUiState, pages: OlderPages, nearEnd: Boolean, load: () -> Unit) {
    val due = pages.due(uiState, nearEnd)
    LaunchedEffect(due, uiState.posts.size + uiState.hidden) {
        if (due) {
            pages.loading(uiState.posts.size)
            load()
        }
    }
}

/** The loaded posts are all in other languages. A few more pages are tried before the reader is asked. */
@Composable
private fun FilteredOut(
    uiState: PublicTimelineUiState,
    pages: OlderPages,
    onLoadOlder: () -> Unit,
    onRetryOlder: () -> Unit,
    onLanguages: () -> Unit,
) {
    LoadOlder(uiState, pages, nearEnd = true, onLoadOlder)
    if (uiState.loadingOlder) {
        LoadingState()
        return
    }
    val failure = uiState.olderFailure
    StateMessage(
        stringResource(R.string.timeline_filtered),
        icon = Icons.Outlined.Language,
        message = if (failure == null) stringResource(R.string.timeline_filtered_hint) else failureMessage(failure),
        action = stringResource(R.string.timeline_languages),
        onAction = onLanguages,
        secondary = if (uiState.hasOlder) stringResource(R.string.timeline_load_older) else null,
        onSecondary = {
            pages.resume()
            if (failure == null) onLoadOlder() else onRetryOlder()
        },
    )
}

/** Why a post is here: the tags of it that the reader follows, in line with its author like the booster of a boost. */
@Composable
private fun FollowedTags(tags: List<String>, open: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(start = 40.dp, end = 16.dp)) {
        tags.forEach { tag ->
            Row(
                Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { open(tag) }.padding(end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Tag, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    tag,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Scrolls once to the saved anchor when it is in the list; when it is gone, the list starts at the newest. An empty list
 * says nothing about the anchor. It scrolls with the first layout, before the list has a position of its own to save.
 */
@Composable
private fun RestorePosition(uiState: PublicTimelineUiState, listState: LazyListState, onRestored: () -> Unit) {
    val restore = uiState.restore ?: return
    if (uiState.posts.isEmpty()) return
    SideEffect {
        val index = uiState.posts.indexOfFirst { it.id == restore.anchorId }
        if (index >= 0) listState.requestScrollToItem(index, restore.offset)
        onRestored()
    }
}

@Composable
private fun Footer(
    uiState: PublicTimelineUiState,
    pages: OlderPages,
    onRetryOlder: () -> Unit,
    onLoadOlder: () -> Unit,
    onReload: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        val failure = uiState.olderFailure
        when {
            failure != null -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(
                    failureMessage(failure),
                    textAlign = TextAlign.Center,
                    style = LocalTextStyle.current.merge(Sentence),
                )
                OutlinedButton(onClick = onRetryOlder, enabled = !uiState.rateLimited) {
                    Text(stringResource(R.string.timeline_retry))
                }
            }

            uiState.loadingOlder -> CircularProgressIndicator()

            uiState.hasOlder && pages.stopped -> EndAction(
                R.string.timeline_filtered_end,
                R.string.timeline_load_older,
            ) {
                pages.resume()
                onLoadOlder()
            }

            uiState.trimmed && uiState.posts.isNotEmpty() -> EndAction(
                R.string.timeline_trimmed,
                R.string.timeline_reload,
                onReload,
            )

            !uiState.hasOlder && uiState.posts.isNotEmpty() -> Text(
                stringResource(R.string.timeline_end),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the end of the list says when there is more behind it, and the way there. */
@Composable
private fun EndAction(message: Int, action: Int, onAction: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onAction) { Text(stringResource(action)) }
    }
}

@Composable
private fun failureMessage(failure: TimelineFailure): String = when (failure) {
    TimelineFailure.NoAnswer -> stringResource(R.string.timeline_no_answer)
    TimelineFailure.Unexpected -> stringResource(R.string.timeline_unexpected)
    is TimelineFailure.Problem -> failure.title
    is TimelineFailure.RateLimited -> stringResource(R.string.timeline_rate_limited)
    TimelineFailure.NotOffered -> stringResource(R.string.timeline_not_offered)
}

/** A message takes the direction of its own words, whatever the layout's direction. */
private val Sentence = TextStyle(textDirection = TextDirection.Content)

private const val SAVE_DELAY_MILLIS = 500L
private const val OLDER_THRESHOLD = 5
private const val FOOTER_KEY = "footer"

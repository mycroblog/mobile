package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import dev.mycroblog.core.designsystem.ComposeButton
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.compactPosts
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.designsystem.post.PostSwipe
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.PostLink
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadFailure
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole
import dev.mycroblog.core.social.InlineActions
import dev.mycroblog.core.social.OpenConversation
import dev.mycroblog.core.social.PostOverflow
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.postSwipe
import kotlinx.coroutines.flow.flowOf

/** The thread's screen with its ViewModel. */
@Composable
internal fun ThreadRoute(
    viewModel: ThreadViewModel,
    context: ReaderContext,
    onReply: (String) -> Unit,
    onCompose: (dev.mycroblog.feature.timeline.api.ComposeKey) -> Unit,
    onQuote: (String, PostVisibility?) -> Unit,
    onEdit: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenHashtag: (String) -> Unit,
    onOpenBoard: (String) -> Unit,
    onOpenVoice: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenMedia: (postId: String, index: Int) -> Unit,
    onBack: () -> Unit,
    onUp: (() -> Unit)?,
) {
    val stored by viewModel.uiState.collectAsStateWithLifecycle()
    val focus = stored.posts.getOrNull(stored.focusIndex)
    val filter = focus?.post?.post?.filterLabel
    var revealed by remember(context, stored.postId, filter) { mutableStateOf(false) }
    val uiState = if (filter != null) {
        stored.copy(openContent = if (revealed) stored.openContent + focus.id else stored.openContent - focus.id)
    } else {
        stored
    }
    val outbox = hiltViewModel<OutboxViewModel>()
    val unsent by remember(context, outbox) {
        if (context.accountId == null) flowOf(OutboxState()) else outbox.observe(context)
    }.collectAsStateWithLifecycle(OutboxState())
    if (context.accountId != null) OutgoingDialogs(context, outbox)
    val social = hiltViewModel<SocialViewModel>()
    if (context.accountId != null && focus?.post?.post?.visibility == PostVisibility.DIRECT) {
        OpenConversation(context, remember(stored.posts) { stored.posts.mapTo(mutableSetOf()) { it.id } }, social)
    }
    val routes = remember(onOpenProfile, onOpenBoard, onOpenPost, onEdit, onCompose) {
        PostRoutes(onOpenProfile, onOpenBoard, onOpenPost, onEdit, onCompose)
    }
    // Not the post itself: a change of it draws only its own row again.
    val focusId = focus?.id
    val compact = compactPosts
    PostMenuDialogs(context, focus?.post, stored.loaded || uiState.gone, social, routes)
    ThreadScreen(
        uiState = uiState,
        compose = {
            if (context.accountId != null &&
                uiState.posts.getOrNull(uiState.focusIndex)?.let {
                    it.post.post.allowsReply && (it.post.post.filterLabel == null || it.id in uiState.openContent)
                } == true &&
                !uiState.gone
            ) {
                ComposeButton(reply = true) { onReply(uiState.postId) }
            }
        },
        onProfile = onOpenProfile.takeIf { context.accountId != null },
        onOpenLink = if (context.accountId == null) {
            null
        } else {
            { link ->
                when (link) {
                    is PostLink.Profile -> onOpenProfile(link.accountId)
                    is PostLink.Hashtag -> onOpenHashtag(link.name)
                }
            }
        },
        inlineActions = if (context.accountId == null) {
            null
        } else {
            { item, contentOpen ->
                val post = item.post.post
                val focused = item.role == ThreadRole.FOCUS
                val readable = post.filterLabel == null || contentOpen
                InlineActions(
                    context,
                    post,
                    onQuote = if (readable) ({ onQuote(post.id, post.visibility) }) else null,
                    onReply = { onReply(post.id) },
                    menu = { saving ->
                        if (focused && readable) PostMenu(context, item.post, routes, saving) else PostOverflow(saving)
                    },
                    compact = compact && !focused,
                )
            }
        },
        compact = compact,
        swipe = if (context.accountId == null) {
            null
        } else {
            { item, contentOpen ->
                val post = item.post.post
                val readable = post.filterLabel == null || contentOpen
                postSwipe(
                    context,
                    post,
                    onQuote = if (readable) ({ onQuote(post.id, post.visibility) }) else null,
                    onReply = { onReply(post.id) },
                    model = social,
                )
            }
        },
        onVote = if (context.accountId == null) {
            null
        } else {
            { item, choices -> social.vote(context, item.post.post, choices) }
        },
        ownId = context.accountId,
        onOpenVoice = onOpenVoice.takeIf { context.accountId != null },
        pending = { id ->
            unsent.posts.filter { it.replyId == id }.forEach { post ->
                OutgoingRow(
                    context,
                    post,
                    outbox,
                    onCompose,
                    Modifier.padding(start = IndentStep),
                )
            }
        },
        onRefresh = viewModel::refresh,
        onToggleContent = { id ->
            if (filter != null && id == focusId) revealed = !revealed else viewModel.toggleContent(id)
        },
        onToggleMedia = viewModel::toggleMedia,
        onOpenPost = onOpenPost,
        onOpenMedia = onOpenMedia,
        onBack = onBack,
        onUp = onUp,
    )
}

/**
 * The thread of a post: the posts it replies to, the post, emphasized with its full time, and the replies, each at
 * its reply depth; pull to refresh reads it again. A post that is gone says so, with a way [onBack]. It holds no state
 * but the list's scroll, which starts once at the post opened.
 *
 * In a [compact] thread (#246) the posts around the opened one have no row of actions: a [swipe] reveals theirs. The
 * opened post keeps its row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadScreen(
    uiState: ThreadUiState,
    onRefresh: () -> Unit,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenMedia: (postId: String, index: Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    compose: @Composable () -> Unit = {},
    pending: @Composable (postId: String) -> Unit = {},
    onVote: ((ThreadPost, List<Int>) -> Unit)? = null,
    ownId: String? = null,
    onOpenVoice: ((String) -> Unit)? = null,
    inlineActions: (@Composable (ThreadPost, contentOpen: Boolean) -> Unit)? = null,
    onProfile: ((String) -> Unit)? = null,
    onOpenLink: ((PostLink) -> Unit)? = null,
    onUp: (() -> Unit)? = null,
    compact: Boolean = false,
    swipe: (@Composable (ThreadPost, contentOpen: Boolean) -> PostSwipe)? = null,
) {
    Scaffold(
        modifier = modifier,
        floatingActionButton = compose,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.thread_title)) },
                navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val failure = uiState.failure
            when {
                uiState.gone -> StateMessage(
                    stringResource(R.string.thread_gone),
                    action = stringResource(R.string.thread_back),
                    onAction = onBack,
                )

                uiState.posts.isEmpty() && failure == null -> LoadingState()

                uiState.posts.isEmpty() && failure != null -> StateMessage(
                    failureMessage(failure),
                    action = stringResource(R.string.timeline_retry),
                    actionEnabled = !uiState.rateLimited,
                    onAction = onRefresh,
                )

                else -> PullToRefreshBox(
                    isRefreshing = uiState.refreshing && uiState.loaded,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    ThreadPosts(
                        uiState,
                        onRefresh,
                        onToggleContent,
                        onToggleMedia,
                        onOpenPost,
                        onOpenMedia,
                        pending,
                        onVote,
                        ownId,
                        onOpenVoice,
                        inlineActions,
                        onProfile,
                        onOpenLink,
                        compact,
                        swipe,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreadPosts(
    uiState: ThreadUiState,
    onRefresh: () -> Unit,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit,
    pending: @Composable (String) -> Unit,
    onVote: ((ThreadPost, List<Int>) -> Unit)?,
    ownId: String?,
    onOpenVoice: ((String) -> Unit)?,
    inlineActions: (@Composable (ThreadPost, Boolean) -> Unit)?,
    onProfile: ((String) -> Unit)?,
    onOpenLink: ((PostLink) -> Unit)?,
    compact: Boolean,
    swipe: (@Composable (ThreadPost, Boolean) -> PostSwipe)?,
) {
    val listState = rememberLazyListState()
    // The list starts once at the post opened, once the thread above it is known; after that it keeps its scroll.
    var positioned by rememberSaveable { mutableStateOf(false) }
    val focusIndex = uiState.focusIndex
    LaunchedEffect(uiState.loaded, focusIndex) {
        if (!positioned && uiState.loaded && focusIndex >= 0) {
            listState.scrollToItem(focusIndex)
            positioned = true
        }
    }
    val sizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val wide = sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    val maxIndent = if (wide) WIDE_MAX_DEPTH else NARROW_MAX_DEPTH
    Column(Modifier.fillMaxSize()) {
        uiState.failure?.let { failure ->
            Banner(failureMessage(failure), enabled = !uiState.rateLimited, onRetry = onRefresh)
        }
        // Still reading the thread around the post shown alone.
        if (!uiState.loaded && uiState.refreshing) {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        ReadingList(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            items(uiState.posts, key = { it.id }, contentType = { it.role }) { item ->
                Column {
                    ThreadItem(
                        inlineActions = inlineActions,
                        onProfile = onProfile,
                        onOpenLink = onOpenLink,
                        item = item,
                        contentOpen = item.id in uiState.openContent,
                        mediaShown = item.id in uiState.shownMedia,
                        maxDepth = maxIndent,
                        onToggleContent = onToggleContent,
                        onToggleMedia = onToggleMedia,
                        onOpenPost = onOpenPost,
                        onOpenMedia = onOpenMedia,
                        onVote = onVote.takeIf { ownId != item.post.post.accountId },
                        onOpenVoice = onOpenVoice,
                        compact = compact,
                        swipe = swipe,
                    )
                    pending(item.id)
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ThreadItem(
    onProfile: ((String) -> Unit)?,
    onOpenLink: ((PostLink) -> Unit)?,
    inlineActions: (@Composable (ThreadPost, Boolean) -> Unit)?,
    item: ThreadPost,
    contentOpen: Boolean,
    mediaShown: Boolean,
    maxDepth: Int,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit,
    onVote: ((ThreadPost, List<Int>) -> Unit)?,
    onOpenVoice: ((String) -> Unit)?,
    compact: Boolean,
    swipe: (@Composable (ThreadPost, Boolean) -> PostSwipe)?,
) {
    val id = item.id
    val focused = item.role == ThreadRole.FOCUS
    // The opened post keeps its row of actions and its counts.
    val compactRow = compact && !focused
    val revealed = if (compactRow) swipe?.invoke(item, contentOpen) else null
    val depth = item.depth.coerceAtMost(maxDepth)
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val post = @Composable {
        PostItem(
            post = item.post,
            contentOpen = contentOpen,
            onToggleContent = { onToggleContent(id) },
            mediaShown = mediaShown,
            onToggleMedia = { onToggleMedia(id) },
            // A reply is indented by its depth, with a line at each level, on the side its language starts from.
            modifier = Modifier
                .drawBehind {
                    val stroke = 2.dp.toPx()
                    for (level in 1..depth) {
                        val x = (IndentStep * level - IndentStep / 2).toPx()
                        val at = if (layoutDirection == LayoutDirection.Ltr) x else size.width - x
                        drawLine(lineColor, Offset(at, 0f), Offset(at, size.height), stroke)
                    }
                }
                .padding(start = IndentStep * depth),
            onOpen = if (focused) null else ({ onOpenPost(id) }),
            onOpenMedia = { index -> onOpenMedia(id, index) },
            onOpenQuote = onOpenPost,
            onProfile = onProfile?.let { profile -> { profile(item.post.post.accountId) } },
            inlineActions = if (inlineActions == null) null else ({ inlineActions(item, contentOpen) }),
            onVote = onVote?.let { vote -> { choices -> vote(item, choices) } },
            onOpenVoice = onOpenVoice,
            onOpenLink = onOpenLink,
            article = item.post.post.article?.takeIf { focused }?.let {
                { ArticleBody(item.post.post) { index -> onOpenMedia(id, index) } }
            },
            focused = focused,
            // The real depth, not the capped indent.
            replyLevel = if (item.role == ThreadRole.DESCENDANT) item.depth else 0,
            compact = compactRow,
            swipe = revealed,
        )
    }
    if (focused) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column {
                post()
                if (item.post.post.pendingBoost || item.post.post.pendingApproval) {
                    Text(
                        stringResource(R.string.compose_pending),
                        Modifier.fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    } else {
        post()
    }
}

@Composable
private fun Banner(message: String, enabled: Boolean, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.readingColumn().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = LocalTextStyle.current.merge(Sentence),
            )
            OutlinedButton(onClick = onRetry, enabled = enabled) { Text(stringResource(R.string.timeline_retry)) }
        }
    }
}

@Composable
private fun failureMessage(failure: ThreadFailure): String = when (failure) {
    ThreadFailure.NoAnswer -> stringResource(R.string.timeline_no_answer)
    ThreadFailure.Unexpected -> stringResource(R.string.thread_unexpected)
    is ThreadFailure.Problem -> failure.title
    is ThreadFailure.RateLimited -> stringResource(R.string.timeline_rate_limited)
    ThreadFailure.Gone -> stringResource(R.string.thread_gone)
}

/** A message takes the direction of its own words, whatever the layout's direction. */
private val Sentence = TextStyle(textDirection = TextDirection.Content)

/** How far each reply level is indented. */
private val IndentStep = 16.dp

/** The deepest a reply is indented in a compact window, and in a wider one; deeper replies stay at that level. */
private const val NARROW_MAX_DEPTH = 3
private const val WIDE_MAX_DEPTH = 6

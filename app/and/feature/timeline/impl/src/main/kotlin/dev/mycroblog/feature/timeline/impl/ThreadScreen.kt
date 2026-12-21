package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import dev.mycroblog.core.designsystem.ComposeButton
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.post.PostItem
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadFailure
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadRole

/** The thread's screen with its ViewModel. */
@Composable
internal fun ThreadRoute(
    viewModel: ThreadViewModel,
    context: ReaderContext,
    onReply: (String) -> Unit,
    onCompose: (dev.mycroblog.feature.timeline.api.ComposeKey) -> Unit,
    onQuote: (String, PostVisibility?) -> Unit,
    onEditArticle: (String) -> Unit,
    onOpenProfile: (String) -> Unit,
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
        inlineActions = { item ->
            val post = item.post.post
            dev.mycroblog.core.social.InlineActions(
                context,
                post,
                onQuote = { onQuote(post.id, post.visibility) },
                onReply = if (item.role == ThreadRole.FOCUS) null else ({ onReply(post.id) }),
                compact = item.role == ThreadRole.FOCUS,
            )
        },
        actions = { item ->
            val post = item.post.post
            if (!item.post.contentHidden || item.id in uiState.openContent) {
                post.voiceRoom?.let { voice ->
                    TextButton(onClick = { onOpenVoice(voice.id) }) {
                        val status = if (voice.open) {
                            stringResource(R.string.thread_voice_open, voice.count ?: 0)
                        } else {
                            stringResource(R.string.thread_voice_ended)
                        }
                        Text(voice.name + " · " + status)
                    }
                }
                post.article?.let {
                    ArticleBody(post.id, it, post.sensitive, post.accountId == context.accountId) {
                        onEditArticle(post.id)
                    }
                }
            }
            if (context.accountId != null && (post.filterLabel == null || item.id in uiState.openContent)) {
                if (context.accountId == post.accountId && post.eventId == null && post.article == null &&
                    post.omittedMediaCount == 0
                ) {
                    Redraft(context, post.id, onCompose)
                }
                PostActions(
                    context,
                    item.post,
                    item.id in uiState.openContent,
                    onOpenProfile,
                    onOpenBoard,
                    onOpenPost,
                    { id -> onQuote(id, post.visibility) },
                )
            }
        },
        pending = { if (context.accountId != null) Outbox(context, uiState.postId, edit = onCompose) },
        onRefresh = viewModel::refresh,
        onToggleContent = { id ->
            if (filter != null && id == focus.id) revealed = !revealed else viewModel.toggleContent(id)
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
    pending: @Composable () -> Unit = {},
    actions: @Composable (ThreadPost) -> Unit = {},
    inlineActions: (@Composable (ThreadPost) -> Unit)? = null,
    onProfile: ((String) -> Unit)? = null,
    onUp: (() -> Unit)? = null,
) {
    Scaffold(
        modifier = modifier,
        floatingActionButton = compose,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.thread_title)) },
                    navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
                )
                pending()
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val failure = uiState.failure
            when {
                uiState.gone -> FullMessage(
                    message = stringResource(R.string.thread_gone),
                    action = stringResource(R.string.thread_back),
                    onAction = onBack,
                )

                uiState.posts.isEmpty() && failure == null -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }

                uiState.posts.isEmpty() && failure != null -> FullMessage(
                    message = failureMessage(failure),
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
                        actions,
                        inlineActions,
                        onProfile,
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
    actions: @Composable (ThreadPost) -> Unit,
    inlineActions: (@Composable (ThreadPost) -> Unit)?,
    onProfile: ((String) -> Unit)?,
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
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            items(uiState.posts, key = { it.id }, contentType = { it.role }) { item ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    ThreadItem(
                        inlineActions = inlineActions,
                        onProfile = onProfile,
                        item = item,
                        uiState = uiState,
                        maxDepth = maxIndent,
                        onToggleContent = onToggleContent,
                        onToggleMedia = onToggleMedia,
                        onOpenPost = onOpenPost,
                        onOpenMedia = onOpenMedia,
                    )
                    if (item.role == ThreadRole.FOCUS) actions(item)
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ThreadItem(
    onProfile: ((String) -> Unit)?,
    inlineActions: (@Composable (ThreadPost) -> Unit)?,
    item: ThreadPost,
    uiState: ThreadUiState,
    maxDepth: Int,
    onToggleContent: (String) -> Unit,
    onToggleMedia: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenMedia: (String, Int) -> Unit,
) {
    val id = item.id
    val focused = item.role == ThreadRole.FOCUS
    val depth = item.depth.coerceAtMost(maxDepth)
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val post = @Composable {
        PostItem(
            post = item.post,
            contentOpen = id in uiState.openContent,
            onToggleContent = { onToggleContent(id) },
            mediaShown = id in uiState.shownMedia,
            onToggleMedia = { onToggleMedia(id) },
            // A reply is indented by its depth, with a line at each level, on the side its language starts from.
            modifier = Modifier
                .widthIn(max = ContentMaxWidth)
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
            inlineActions = if (inlineActions == null) null else ({ inlineActions(item) }),
            focused = focused,
            // The real depth, not the capped indent.
            replyLevel = if (item.role == ThreadRole.DESCENDANT) item.depth else 0,
        )
    }
    if (focused) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) { post() }
        }
    } else {
        post()
    }
}

/** A thread with nothing open in it yet: the detail pane beside a timeline at an expanded width. */
@Composable
internal fun ThreadPlaceholder() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.thread_placeholder),
            style = MaterialTheme.typography.bodyLarge.merge(Sentence),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Banner(message: String, enabled: Boolean, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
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

/** A message in the middle of the screen, with an action. */
@Composable
private fun FullMessage(message: String, action: String, onAction: () -> Unit, actionEnabled: Boolean = true) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge.merge(Sentence), textAlign = TextAlign.Center)
        Button(onClick = onAction, enabled = actionEnabled) { Text(action) }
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

/** The widest a post grows, so that its lines stay readable in a wide window. */
private val ContentMaxWidth = 600.dp

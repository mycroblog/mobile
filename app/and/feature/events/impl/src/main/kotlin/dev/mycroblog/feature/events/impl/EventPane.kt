package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureSnackbar
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPage
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.social.EmptyFeed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventScreen.EventFrame(
    title: Int,
    actions: @Composable RowScope.() -> Unit = {},
    button: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { up?.let { NavigateUpButton(onClick = it) } },
                actions = actions,
            )
        },
        floatingActionButton = button,
        snackbarHost = { FailureSnackbar(model.failure) { model.failure = null } },
    ) { padding -> Box(Modifier.padding(padding).fillMaxSize()) { content() } }
}

@Composable
internal fun EventScreen.page(feed: EventFeed): EventPage {
    val page by remember(feed) { model.observe(feed) }.collectAsStateWithLifecycle()
    return page ?: EventPage()
}

/** The event [id] itself, which says what this account may do about it. */
@Composable
internal fun EventScreen.event(id: String): EventInfo? = page(EventFeed(EventSection.DETAILS, id)).events.firstOrNull()

/** Reads [feed] as its screen shows, and again when the reader comes back to it. */
@Composable
internal fun EventScreen.Follow(feed: EventFeed) {
    LifecycleStartEffect(feed) {
        if (!model.load(feed).loading) model.refresh(feed, pulled = false)
        onStopOrDispose {}
    }
}

/** The [rows] of [page], which is what is known of [feed], or in their place why there are none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventScreen.EventRows(
    feed: EventFeed,
    page: EventPage,
    count: Int,
    empty: EmptyFeed,
    bottom: Int = 16,
    list: LazyListState = rememberTabListState(),
    header: (@Composable () -> Unit)? = null,
    rows: LazyListScope.() -> Unit,
) {
    val load = model.load(feed)
    val failure = load.failure
    Follow(feed)
    val stored by remember(feed) { model.observe(feed) }.collectAsStateWithLifecycle()
    val scrolled by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    // A list without its entries would lose the place it comes back to. A header has nothing to lose at its start.
    if (stored == null && (header == null || scrolled)) return
    LoadOlderAtEnd(
        list,
        canLoad = page.more && !load.loading && !load.loadingOlder && load.olderFailure == null,
    ) { model.loadOlder(feed) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (failure != null && page.loaded) FailureBanner(failure, { model.refresh(feed, pulled = false) })
        PullToRefreshBox(load.refreshing, { model.refresh(feed) }, Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                Modifier.widthIn(max = 640.dp).fillMaxSize().align(Alignment.TopCenter),
                state = list,
                contentPadding = PaddingValues(bottom = bottom.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                if (header != null) item(key = "header") { header() }
                if (count == 0 && !(page.loaded && page.more)) {
                    item(key = "state") {
                        Box(Modifier.fillParentMaxHeight(if (header == null) 1f else HEADED_STATE).fillMaxWidth()) {
                            when {
                                page.loaded -> StateMessage(
                                    empty.title,
                                    icon = empty.icon,
                                    message = empty.message,
                                    action = empty.action,
                                    onAction = empty.onAction,
                                )

                                failure != null -> FailureState(failure, { model.refresh(feed, pulled = false) })

                                else -> LoadingState()
                            }
                        }
                    }
                }
                rows()
                pageFooter(load.loadingOlder, load.olderFailure) { model.loadOlder(feed) }
            }
        }
    }
}

/** The height of a state's message under a header, as a part of the list's. */
private const val HEADED_STATE = 0.6f

/** The room a list leaves for the button over its end. */
internal const val BUTTON_SPACE = 88

internal val votes = mapOf("yes" to R.string.event_yes, "maybe" to R.string.event_maybe, "no" to R.string.event_no)
internal val answers = mapOf(
    "going" to R.string.event_going,
    "maybe" to R.string.event_maybe,
    "declined" to R.string.event_declined,
)
internal val visibility = mapOf(
    "public" to R.string.event_public_event,
    "followers" to R.string.event_followers,
    "following" to R.string.event_following,
    "mutuals" to R.string.event_mutuals,
    "invited" to R.string.event_invited,
)

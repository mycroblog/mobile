package dev.mycroblog.feature.notifications.impl

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.ComposeButton
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.LocalRowDialogs
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.ReaderControls
import dev.mycroblog.core.designsystem.ReadingPlace
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.social.PostPreview
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.noticeText
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.timeline.api.ThreadKey

@Composable
internal fun ChooseNotification() {
    StateMessage(stringResource(R.string.notifications_choose), icon = Icons.Outlined.Notifications)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationsScreen(
    context: ReaderContext,
    model: NotificationsViewModel,
    up: (() -> Unit)?,
    requestPush: (() -> Unit)?,
    requests: (SocialKind) -> Unit,
    profile: (String) -> Unit,
    social: SocialViewModel = hiltViewModel(),
    open: (NotificationGroup) -> Unit,
) {
    val inbox by remember(context) { model.inbox(context) }.collectAsStateWithLifecycle()
    val stored = inbox?.items.orEmpty()
    val page = inbox?.page ?: StoredNotifications()
    val rows = remember(stored, model.hidden) { stored.filterNot { it.id in model.hidden } }
    LaunchedEffect(context) { model.load(context) }
    DeclineQuestion(context, model, inbox?.items)
    val latestRequest = rows.firstOrNull { it.type.endsWith("_request") }
    LaunchedEffect(latestRequest?.id) { if (latestRequest != null) model.refreshRequests(context) }
    DisposableEffect(context) { onDispose { model.sendDismissal(context) } }
    var mentions by rememberSaveable(context.key) { mutableStateOf(false) }
    var marking by rememberSaveable { mutableStateOf(false) }
    val newest = stored.firstOrNull()?.id
    if (marking && newest != null) {
        ConfirmDialog(
            title = stringResource(R.string.notifications_confirm_all),
            confirm = stringResource(R.string.notifications_mark_all),
            onConfirm = {
                marking = false
                model.markThrough(context, newest)
            },
            onDismiss = { marking = false },
        )
    }
    val snackbars = remember { SnackbarHostState() }
    Messages(context, model, snackbars)
    val actions = LocalReaderActions.current
    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        floatingActionButton = {
            if (actions?.account?.takeUnless { it.needsSignIn }?.context == context) {
                ComposeButton { actions.compose(null) }
            }
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.notifications_title)) },
                navigationIcon = { if (up != null) NavigateUpButton(up) else ReaderControls() },
                actions = {
                    if (up != null) ReaderControls()
                    OverflowMenu(
                        listOf(
                            MenuAction(
                                stringResource(R.string.notifications_mark_all),
                                Icons.Outlined.DoneAll,
                                enabled = newest != null && page.unreadCount > 0 && !model.marking(context),
                            ) { marking = true },
                            MenuAction(stringResource(R.string.notifications_requests), Icons.Outlined.Inbox) {
                                requests(SocialKind.NOTIFICATION_REQUESTS)
                            },
                        ),
                        listOfNotNull(
                            requestPush?.let {
                                MenuAction(
                                    stringResource(R.string.notifications_enable),
                                    Icons.Outlined.NotificationsActive,
                                    onClick = it,
                                )
                            },
                        ),
                    )
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(if (mentions) 1 else 0) {
                Tab(!mentions, { mentions = false }, text = { Text(stringResource(R.string.notifications_all)) })
                Tab(mentions, { mentions = true }, text = { Text(stringResource(R.string.notifications_mentions)) })
            }
            // A list without its entries would lose the place it comes back to.
            inbox?.requests?.let { waiting ->
                Inbox(context, model, social, rows, page, waiting, mentions, requestPush, requests, profile, open)
            }
        }
    }
}

/** Offers to take a dismissal back for a while before it is sent. */
@Composable
private fun Messages(context: ReaderContext, model: NotificationsViewModel, snackbars: SnackbarHostState) {
    val dismissed = stringResource(R.string.notifications_dismissed)
    val undo = stringResource(R.string.notifications_undo)
    val dismissing = model.dismissing
    LaunchedEffect(dismissing) {
        if (dismissing == null) return@LaunchedEffect
        val result = snackbars.showSnackbar(dismissed, undo, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) model.undoDismissal() else model.sendDismissal(context)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Inbox(
    context: ReaderContext,
    model: NotificationsViewModel,
    social: SocialViewModel,
    rows: List<NotificationItem>,
    page: StoredNotifications,
    waiting: NotificationRequests,
    mentions: Boolean,
    requestPush: (() -> Unit)?,
    requests: (SocialKind) -> Unit,
    profile: (String) -> Unit,
    open: (NotificationGroup) -> Unit,
) {
    val groups = remember(rows, mentions) { groupNotifications(rows, mentions) }
    val list = rememberTabListState()
    val newest = groups.firstOrNull()?.latest?.id
    // Capture the position before lazy layout anchors the old first notification by key. The list knows its position
    // also before it is measured, as on coming back to it. The first row is the top when nothing waits above it.
    val followNewest = remember(context, newest, mentions) {
        Snapshot.withoutReadObservation { list.firstVisibleItemIndex <= 1 && list.firstVisibleItemScrollOffset == 0 }
    }
    val busy by rememberUpdatedState(LocalRowDialogs.current?.busy == true)
    LaunchedEffect(context, newest) { if (followNewest && !busy && newest != null) list.scrollToItem(0) }
    // What waits for a decision stays at the top, and new rows would push away the one that has something open.
    DisposableEffect(context, newest) {
        if (followNewest && busy) {
            val row = list.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
                groups.indexOfFirst { it.key == item.key }.takeIf { it >= 0 }?.let { it + 1 to item.offset }
            }
            if (row != null) list.requestScrollToItem(row.first, -row.second)
        }
        onDispose {}
    }
    val followers = groups.filter { it.latest.type == "follow" }.mapNotNull { it.latest.account?.id }.distinct()
    LaunchedEffect(context, followers) { model.checkFollowed(context, followers) }
    LoadOlderAtEnd(
        list,
        page.hasOlder && !model.loading && !model.loadingOlder && model.olderFailure == null,
    ) { model.loadOlder(context) }
    val shownGroups by rememberUpdatedState(groups)
    ReadingPlace(list) { keys ->
        val shown = keys.toSet()
        model.reading(context, shownGroups.filter { it.key in shown }.flatMap { group -> group.items.map { it.id } })
    }
    val failure = model.failure
    val reload = { model.load(context) }
    if (failure != null && rows.isNotEmpty()) FailureBanner(failure, reload)
    PullToRefreshBox(model.refreshing, { model.load(context, pulled = true) }, Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(bottom = 88.dp),
        ) {
            item(key = "waiting") {
                Column {
                    if (requestPush != null) AlertCard(requestPush)
                    PendingRequests(waiting, requests)
                }
            }
            // A page without a mention goes on to the next one.
            if (groups.isEmpty() && !(page.hasOlder && page.loaded && failure == null)) {
                item(key = "state") {
                    Box(Modifier.fillParentMaxHeight(STATE_HEIGHT).fillMaxWidth()) {
                        when {
                            failure != null && rows.isEmpty() -> FailureState(failure, reload)

                            !page.loaded -> LoadingState()

                            else -> StateMessage(
                                stringResource(
                                    if (mentions) {
                                        R.string.notifications_no_mentions
                                    } else {
                                        R.string.notifications_none
                                    },
                                ),
                                icon = Icons.Outlined.Notifications,
                            )
                        }
                    }
                }
            }
            items(groups, key = { it.key }, contentType = { "notification" }) { group ->
                NotificationRow(context, group, waiting, model, social, profile) { open(group) }
                HorizontalDivider()
            }
            pageFooter(model.loadingOlder, model.olderFailure) { model.loadOlder(context) }
        }
    }
}

private const val STATE_HEIGHT = 0.7f

/** Offers alerts until the reader takes the offer or puts it away; the menu of the screen keeps it. */
@Composable
private fun AlertCard(enable: () -> Unit) {
    val store = LocalContext.current.run { remember { getSharedPreferences("notifications", Context.MODE_PRIVATE) } }
    var shown by remember { mutableStateOf(!store.getBoolean(ALERTS_DECLINED, false)) }
    if (!shown) return
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.notifications_enable), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.notifications_enable_help))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = enable) { Text(stringResource(R.string.notifications_turn_on)) }
                TextButton(onClick = {
                    store.edit { putBoolean(ALERTS_DECLINED, true) }
                    shown = false
                }) { Text(stringResource(R.string.notifications_not_now)) }
            }
        }
    }
}

private const val ALERTS_DECLINED = "alertsDeclined"

/** What waits for a decision, in one row. It opens the only kind there is, or asks which. */
@Composable
private fun PendingRequests(pending: NotificationRequests, open: (SocialKind) -> Unit) {
    val follows = pending.follows.size
    val interactions = pending.interactions.size
    val held = pending.held.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val waiting = buildList {
        if (follows > 0) {
            val count = follows.toString() + if (pending.moreFollows) "+" else ""
            add(
                SocialKind.FOLLOW_REQUESTS to
                    pluralStringResource(R.plurals.notifications_follow_requests, follows, count),
            )
        }
        if (interactions > 0) {
            val count = interactions.toString() + if (pending.moreInteractions) "+" else ""
            add(
                SocialKind.INTERACTION_REQUESTS to
                    pluralStringResource(R.plurals.notifications_interaction_requests, interactions, count),
            )
        }
        if (held > 0) {
            add(SocialKind.NOTIFICATION_REQUESTS to pluralStringResource(R.plurals.notifications_held, held, held))
        }
    }
    if (waiting.isEmpty()) return
    var choosing by remember { mutableStateOf(false) }
    Box {
        ListItem(
            modifier = Modifier.clickable { waiting.singleOrNull()?.let { open(it.first) } ?: run { choosing = true } },
            leadingContent = { Icon(Icons.Outlined.Inbox, null) },
            content = { Text(stringResource(R.string.notifications_waiting)) },
            supportingContent = { Text(waiting.joinToString(" · ") { it.second }) },
            trailingContent = if (waiting.size > 1) ({ Icon(Icons.Outlined.ArrowDropDown, null) }) else null,
        )
        DropdownMenu(choosing, { choosing = false }) {
            for ((kind, label) in waiting) {
                DropdownMenuItem(text = { Text(label) }, onClick = {
                    choosing = false
                    open(kind)
                })
            }
        }
    }
    HorizontalDivider()
}

/** A notification that has no other place to open: all it tells, and the pages where the reader can act on it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationNotice(
    context: ReaderContext,
    id: String,
    model: NotificationsViewModel,
    up: (() -> Unit)?,
    open: (NavKey) -> Unit,
) {
    val rows by remember(context) { model.items(context) }.collectAsStateWithLifecycle(null)
    val item = rows?.firstOrNull { it.id == id }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.notifications_title)) },
                navigationIcon = { if (up != null) NavigateUpButton(up) },
            )
        },
    ) { padding ->
        when {
            item != null -> Notice(context, item, open, Modifier.padding(padding))

            rows == null -> LoadingState(Modifier.padding(padding))

            else -> StateMessage(
                stringResource(R.string.notifications_notice_unavailable),
                Modifier.padding(padding),
                Icons.Outlined.Notifications,
            )
        }
    }
}

@Composable
private fun Notice(context: ReaderContext, item: NotificationItem, open: (NavKey) -> Unit, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val filter = item.post?.post?.filterLabel
        RunsText(
            if (filter == null) {
                noticeText(item.type, item.account)
            } else {
                listOf(TextRun(stringResource(R.string.notifications_filtered, filter)))
            },
            item.account?.emojis.orEmpty(),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            readerDate(item.createdAt),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (filter == null) {
            item.details.reaction?.let { ReactionGlyph(it) }
            for (line in noticeLines(item)) Text(line)
        }
        item.post?.let { post ->
            Card(onClick = { open(ThreadKey(context, post.post.id)) }, Modifier.fillMaxWidth()) {
                PostPreview(post, Modifier.padding(16.dp), maxLines = 6)
            }
        }
        item.account?.let { account ->
            OutlinedButton(onClick = { open(AccountProfileKey(account.id)) }) {
                Text(stringResource(R.string.notifications_profile))
            }
        }
        when (item.type) {
            "auto_delete_limit" -> WebPage(context, "auto-delete", R.string.notifications_retention)

            "service_closure" -> if (item.details.reason != "withdrawn") {
                WebPage(context, "export", R.string.notifications_export)
            }
        }
    }
}

/** A page of the account's settings on the server. */
@Composable
private fun WebPage(context: ReaderContext, page: String, label: Int) {
    val links = LocalUriHandler.current
    FilledTonalButton(onClick = { links.openUri("${context.origin}/settings/account/$page") }) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.align(Alignment.CenterVertically))
        Text(stringResource(label), Modifier.padding(start = 8.dp))
    }
}

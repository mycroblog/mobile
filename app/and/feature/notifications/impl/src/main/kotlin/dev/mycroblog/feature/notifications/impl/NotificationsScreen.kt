package dev.mycroblog.feature.notifications.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TextRun
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ChooseNotification() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.notifications_choose))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotificationPane(title: String, up: (() -> Unit)?, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = { if (up != null) NavigateUpButton(up) })
        },
    ) { padding -> content(Modifier.fillMaxSize().padding(padding)) }
}

@Composable
internal fun NotificationsScreen(
    context: ReaderContext,
    model: NotificationsViewModel,
    up: (() -> Unit)?,
    requestPush: (() -> Unit)?,
    requests: () -> Unit,
    open: (NotificationItem) -> Unit,
) {
    val rows by remember(context) { model.items(context) }.collectAsStateWithLifecycle(emptyList())
    val page by remember(context) { model.state(context) }.collectAsStateWithLifecycle(StoredNotifications())
    LaunchedEffect(context) { model.load(context) }
    NotificationPane(stringResource(R.string.notifications_title), up) { modifier ->
        PullToRefreshBox(isRefreshing = model.busy && page.loaded, onRefresh = {
            model.load(context)
        }, modifier = modifier) {
            val list = rememberLazyListState()
            val newest = rows.firstOrNull()?.id
            // Capture the position before lazy layout anchors the old first notification by key.
            val followNewest = remember(context, newest) { !list.canScrollBackward }
            LaunchedEffect(context, newest) {
                if (followNewest && newest != null) list.scrollToItem(0)
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, horizontalAlignment = Alignment.CenterHorizontally) {
                item {
                    FlowRow {
                        TextButton(onClick = requests) { Text(stringResource(R.string.notifications_requests)) }
                        if (newest != null && page.unreadCount > 0) {
                            ConfirmAction(
                                R.string.notifications_mark_all,
                                R.string.notifications_confirm_all,
                                !model.busy,
                            ) {
                                model.markThrough(context, newest)
                            }
                        }
                        if (requestPush !=
                            null
                        ) {
                            TextButton(onClick = requestPush) {
                                Text(stringResource(R.string.notifications_enable))
                            }
                        }
                    }
                }
                if (model.failed) {
                    item { Retry(stringResource(R.string.notifications_failed)) { model.load(context) } }
                }
                model.readFailure?.let { id ->
                    item { Retry(stringResource(R.string.notifications_mark_failed)) { model.read(context, id) } }
                }
                if (rows.isEmpty() && !model.failed) {
                    item {
                        if (page.loaded) {
                            Text(stringResource(R.string.notifications_none), Modifier.padding(24.dp))
                        } else {
                            CircularProgressIndicator(Modifier.padding(24.dp))
                        }
                    }
                }
                items(rows, key = { it.id }) { item ->
                    NotificationRow(item, enabled = !model.busy, dismiss = {
                        model.dismiss(context, item.id)
                    }) { open(item) }
                    HorizontalDivider()
                }
                if (page.hasOlder) {
                    item {
                        TextButton(enabled = !model.busy, onClick = { model.load(context, older = true) }) {
                            Text(stringResource(R.string.notifications_older))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Retry(message: String, retry: () -> Unit) {
    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry) { Text(stringResource(R.string.notifications_retry)) }
    }
}

@Composable
private fun ConfirmAction(label: Int, confirmation: Int, enabled: Boolean, click: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = enabled) { Text(stringResource(label)) }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(confirmation)) },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    open = false
                    click()
                }) { Text(stringResource(label)) }
            },
            dismissButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun NotificationRow(item: NotificationItem, enabled: Boolean, dismiss: () -> Unit, open: () -> Unit) {
    val actor = item.account
    val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.createdAt))
    val excerpt = item.post?.let { post ->
        post.contentWarning?.plain() ?: post.content.joinToString(" ") { it.runs.plain() }
    }
    ListItem(
        modifier = Modifier.clickable(
            enabled =
                item.post != null || actor != null || !item.read || item.eventId != null || item.voiceRoomId != null,
            onClick = open,
        ),
        trailingContent = {
            ConfirmAction(R.string.notifications_dismiss, R.string.notifications_confirm_dismiss, enabled, dismiss)
        },
        leadingContent = actor?.avatar?.let { url ->
            { AsyncImage(url, contentDescription = null, modifier = Modifier.size(40.dp).clip(CircleShape)) }
        },
        overlineContent = {
            val time = if (item.read) date else stringResource(R.string.notifications_unread) + " · " + date
            val colors = MaterialTheme.colorScheme
            Text(
                time,
                color = if (item.read) colors.onSurfaceVariant else colors.primary,
            )
        },
        supportingContent = excerpt?.takeIf { it.isNotBlank() }?.let { text ->
            { Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        },
    ) { Text(summary(item), fontWeight = if (item.read) FontWeight.Normal else FontWeight.Bold) }
}

@Composable
private fun summary(item: NotificationItem): String {
    val actor = item.account?.handle ?: item.account?.displayName?.plain()
    val name = actor ?: stringResource(R.string.notifications_unknown)
    val title = when (item.type) {
        "mention" -> R.string.notifications_mention

        "favourite" -> R.string.notifications_favourite

        "boost" -> R.string.notifications_boost

        "follow" -> R.string.notifications_follow

        "follow_request" -> R.string.notifications_follow_request

        "follow_accepted" -> R.string.notifications_follow_accepted

        "quote" -> R.string.notifications_quote

        "reaction" -> R.string.notifications_reaction

        "status" -> R.string.notifications_status

        else -> {
            val kind = item.type.replace('_', ' ').replaceFirstChar { it.titlecase() }
            return actor?.let { stringResource(R.string.notifications_other, it, kind) } ?: kind
        }
    }
    return stringResource(title, name)
}

private fun List<ContentRun>.plain(): String = joinToString("") {
    when (it) {
        is TextRun -> it.text
        is EmojiRun -> ":${it.shortcode}:"
    }
}

@Composable
internal fun NotificationAccount(
    context: ReaderContext,
    id: String,
    model: NotificationsViewModel,
    up: (() -> Unit)?,
    profile: () -> Unit,
) {
    val account by remember(context, id) { model.account(context, id) }.collectAsStateWithLifecycle(null)
    NotificationPane(stringResource(R.string.notifications_account), up) { modifier ->
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val actor = account
            if (actor == null) {
                Text(stringResource(R.string.notifications_gone))
            } else {
                actor.avatar?.let { AsyncImage(it, null, Modifier.size(88.dp).clip(CircleShape)) }
                Text(actor.displayName.plain(), style = MaterialTheme.typography.headlineSmall)
                actor.handle?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                TextButton(onClick = profile) { Text(stringResource(R.string.notifications_profile)) }
            }
        }
    }
}

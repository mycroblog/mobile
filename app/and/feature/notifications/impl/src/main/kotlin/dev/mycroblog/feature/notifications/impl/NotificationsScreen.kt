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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.EmojiRun
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.social.ReportButton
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
private fun NotificationPane(
    title: String,
    up: (() -> Unit)?,
    inbox: ReaderContext? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val actions = dev.mycroblog.core.designsystem.LocalReaderActions.current
    Scaffold(
        floatingActionButton = {
            if (actions != null && inbox != null &&
                actions.account?.takeUnless { it.needsSignIn }?.context == inbox
            ) {
                dev.mycroblog.core.designsystem.ComposeButton { actions.compose(null) }
            }
        },
        topBar = {
            TopAppBar(
                title = { Text(title) },
                actions = {
                    if (up != null && inbox != null) dev.mycroblog.core.designsystem.ReaderControls()
                },
                navigationIcon = {
                    if (up != null) {
                        NavigateUpButton(up)
                    } else if (inbox != null) {
                        dev.mycroblog.core.designsystem.ReaderControls()
                    }
                },
            )
        },
    ) { padding -> content(Modifier.fillMaxSize().padding(padding)) }
}

@Composable
internal fun NotificationsScreen(
    context: ReaderContext,
    model: NotificationsViewModel,
    up: (() -> Unit)?,
    requestPush: (() -> Unit)?,
    requests: (SocialKind) -> Unit,
    open: (NotificationGroup) -> Unit,
) {
    val rows by remember(context) { model.items(context) }.collectAsStateWithLifecycle(emptyList())
    val page by remember(context) { model.state(context) }.collectAsStateWithLifecycle(StoredNotifications())
    var mentions by rememberSaveable(context.key) { mutableStateOf(false) }
    val groups = remember(rows, mentions) { groupNotifications(rows, mentions) }
    LaunchedEffect(context) { model.load(context) }
    val latestRequest = rows.firstOrNull { it.type.endsWith("_request") }
    LaunchedEffect(latestRequest?.id) {
        if (latestRequest != null) model.refreshRequests(context)
    }
    NotificationPane(stringResource(R.string.notifications_title), up, context) { modifier ->
        PullToRefreshBox(isRefreshing = model.busy && page.loaded, onRefresh = {
            model.load(context)
        }, modifier = modifier) {
            val list = rememberTabListState()
            val newest = groups.firstOrNull()?.latest?.id
            // Capture the position before lazy layout anchors the old first notification by key.
            val followNewest = remember(context, newest, mentions) { !list.canScrollBackward }
            LaunchedEffect(context, newest) {
                if (followNewest && newest != null) list.scrollToItem(0)
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item {
                    FlowRow {
                        FilterChip(selected = !mentions, onClick = {
                            mentions = false
                        }, label = { Text(stringResource(R.string.notifications_all)) })
                        FilterChip(selected = mentions, onClick = {
                            mentions = true
                        }, label = { Text(stringResource(R.string.notifications_mentions)) })
                        val pending = model.requests
                        TextButton(onClick = { requests(SocialKind.NOTIFICATION_REQUESTS) }) {
                            Text(
                                if (pending.held ==
                                    0L
                                ) {
                                    stringResource(R.string.notifications_requests)
                                } else {
                                    pluralStringResource(
                                        R.plurals.notifications_held,
                                        pending.senders.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                                        pending.held,
                                        pending.senders,
                                    )
                                },
                            )
                        }
                        if (pending.follows.isNotEmpty()) {
                            TextButton(onClick = { requests(SocialKind.FOLLOW_REQUESTS) }) {
                                Text(
                                    stringResource(
                                        R.string.notifications_follows,
                                        pending.follows.size.toString() + if (pending.moreFollows) "+" else "",
                                    ),
                                )
                            }
                        }
                        if (pending.interactions.isNotEmpty()) {
                            TextButton(onClick = { requests(SocialKind.INTERACTION_REQUESTS) }) {
                                Text(
                                    stringResource(
                                        R.string.notifications_interactions,
                                        pending.interactions.size.toString() +
                                            if (pending.moreInteractions) "+" else "",
                                    ),
                                )
                            }
                        }
                        if (!mentions && newest != null && page.unreadCount > 0) {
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
                    item {
                        Retry(stringResource(R.string.notifications_mark_failed)) { model.read(context, listOf(id)) }
                    }
                }
                if (groups.isEmpty() && !model.failed) {
                    item {
                        if (page.loaded) {
                            Text(stringResource(R.string.notifications_none), Modifier.padding(24.dp))
                        } else {
                            CircularProgressIndicator(Modifier.padding(24.dp))
                        }
                    }
                }
                items(groups, key = { it.latest.id }) { group ->
                    NotificationRow(context, group, model) { open(group) }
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
private fun NotificationRow(
    context: ReaderContext,
    group: NotificationGroup,
    model: NotificationsViewModel,
    open: () -> Unit,
) {
    val item = group.latest
    val read = group.unread.isEmpty()
    val enabled = !model.busy
    val filter = item.post?.post?.filterLabel
    val actor = item.account.takeIf { filter == null }
    val date = dev.mycroblog.core.designsystem.readerDate(item.createdAt)
    val excerpt = item.post?.takeIf { filter == null }?.let { post ->
        post.contentWarning?.plain() ?: post.content.joinToString(" ") { it.runs.plain() }
    }
    ListItem(
        modifier = Modifier.clickable(
            enabled = item.destination(context) != null || !read,
            onClick = open,
        ),

        leadingContent = actor?.avatar?.let { url ->
            { MotionImage(url, contentDescription = null, modifier = Modifier.size(40.dp).clip(CircleShape)) }
        },
        overlineContent = {
            val time = if (read) date else stringResource(R.string.notifications_unread) + " · " + date
            val colors = MaterialTheme.colorScheme
            Text(
                time,
                color = if (read) colors.onSurfaceVariant else colors.primary,
            )
        },
        supportingContent = {
            Column {
                if (filter == null) {
                    val reaction = item.details.reaction
                    if (reaction != null) {
                        dev.mycroblog.core.designsystem.post.ReactionGlyph(reaction)
                    } else {
                        item.details.description?.let { Text(it) }
                    }
                    if (!excerpt.isNullOrBlank()) Text(excerpt, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                FlowRow {
                    val decision = model.decisions[item.id]
                    val pending = model.requests
                    if (decision != null) {
                        Text(
                            stringResource(
                                when {
                                    item.type == "follow" -> R.string.notifications_follow_queued
                                    decision -> R.string.notifications_done
                                    else -> R.string.notifications_declined
                                },
                            ),
                        )
                    } else if (actor != null && item.type == "follow") {
                        TextButton(enabled = enabled, onClick = { model.followBack(context, item) }) {
                            Text(stringResource(R.string.notifications_follow_back))
                        }
                    } else if (actor != null && (
                            (item.type == "follow_request" && actor.id in pending.follows) ||
                                (item.type.endsWith("_request") && item.details.interactionId in pending.interactions)
                            )
                    ) {
                        TextButton(enabled = enabled, onClick = { model.decide(context, item, true) }) {
                            Text(stringResource(R.string.notifications_approve))
                        }
                        TextButton(enabled = enabled, onClick = { model.decide(context, item, false) }) {
                            Text(stringResource(R.string.notifications_decline))
                        }
                    }
                    if (actor != null && actor.id != context.accountId) {
                        ReportButton(
                            context,
                            ReportTarget.Person(
                                actor,
                                item.post?.takeIf {
                                    it.author.id == actor.id
                                },
                            ),
                        )
                    }
                    ConfirmAction(
                        R.string.notifications_dismiss,
                        if (group.items.size >
                            1
                        ) {
                            R.string.notifications_confirm_group
                        } else {
                            R.string.notifications_confirm_dismiss
                        },
                        enabled,
                    ) { model.dismiss(context, group.items) }
                }
            }
        },
    ) {
        Text(
            if (filter ==
                null
            ) {
                summary(item, group.otherActors)
            } else {
                stringResource(R.string.notifications_filtered, filter)
            },
            fontWeight = if (read) FontWeight.Normal else FontWeight.Bold,
        )
    }
}

@Composable
private fun summary(item: NotificationItem, others: Int): String {
    val actor = item.account?.handle ?: item.account?.displayName?.plain()
    val first = actor ?: stringResource(R.string.notifications_unknown)
    val name = if (others == 0) {
        first
    } else {
        pluralStringResource(R.plurals.notifications_group, others, first, others)
    }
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
            val kind = stringResource(notificationKind(item.type))
            return if (actor != null) stringResource(R.string.notifications_other, name, kind) else kind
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
                actor.avatar?.let { MotionImage(it, null, Modifier.size(88.dp).clip(CircleShape)) }
                Text(actor.displayName.plain(), style = MaterialTheme.typography.headlineSmall)
                actor.handle?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                TextButton(onClick = profile) { Text(stringResource(R.string.notifications_profile)) }
            }
        }
    }
}

@Composable
internal fun NotificationNotice(context: ReaderContext, id: String, model: NotificationsViewModel, up: (() -> Unit)?) {
    val rows by remember(context) { model.items(context) }.collectAsStateWithLifecycle(emptyList())
    val item = rows.firstOrNull { it.id == id }
    NotificationPane(stringResource(R.string.notifications_title), up) { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (item == null) {
                Text(stringResource(R.string.notifications_notice_unavailable))
            } else {
                val filter = item.post?.post?.filterLabel
                if (filter == null) {
                    Text(summary(item, 0), style = MaterialTheme.typography.titleLarge)
                    val reaction = item.details.reaction
                    if (reaction != null) {
                        dev.mycroblog.core.designsystem.post.ReactionGlyph(reaction)
                    } else {
                        item.details.description?.let { Text(it) }
                    }
                } else {
                    Text(stringResource(R.string.notifications_filtered, filter))
                }
                Text(dev.mycroblog.core.designsystem.readerDate(item.createdAt))
                val links = androidx.compose.ui.platform.LocalUriHandler.current
                if (item.type == "auto_delete_limit") {
                    TextButton(onClick = { links.openUri("${context.origin}/settings/account/auto-delete") }) {
                        Text(stringResource(R.string.notifications_retention))
                    }
                }
            }
        }
    }
}

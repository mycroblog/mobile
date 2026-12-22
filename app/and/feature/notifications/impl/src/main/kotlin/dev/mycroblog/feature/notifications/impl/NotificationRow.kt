package dev.mycroblog.feature.notifications.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.HowToReg
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.MoveUp
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.PostAdd
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.relativeTime
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.social.FollowFailure
import dev.mycroblog.core.social.PostPreview
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.noticeText
import dev.mycroblog.core.social.pendingAction
import dev.mycroblog.core.social.reportAction

/** A group of notifications, which a swipe takes out of the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationRow(
    context: ReaderContext,
    group: NotificationGroup,
    requests: NotificationRequests,
    model: NotificationsViewModel,
    social: SocialViewModel,
    profile: (String) -> Unit,
    open: () -> Unit,
) {
    val dismiss = { model.dismiss(context, group.items) }
    // Not kept with the list: a dismissal that is taken back shows the row in its place again.
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { it / 2 } }
    SwipeToDismissBox(
        state = swipe,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 24.dp),
                contentAlignment = if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                    Alignment.CenterEnd
                } else {
                    Alignment.CenterStart
                },
            ) {
                Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        },
        onDismiss = { dismiss() },
    ) {
        Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            Notification(context, group, requests, model, social, dismiss, open)
            if (group.items.size > 1) People(group, profile)
        }
    }
}

@Composable
private fun Notification(
    context: ReaderContext,
    group: NotificationGroup,
    requests: NotificationRequests,
    model: NotificationsViewModel,
    social: SocialViewModel,
    dismiss: () -> Unit,
    open: () -> Unit,
) {
    val item = group.latest
    val read = group.unread.isEmpty()
    val filter = item.post?.post?.filterLabel
    val actor = item.account.takeIf { filter == null }
    ListItem(
        modifier = Modifier.clickable(onClick = open),
        verticalAlignment = Alignment.Top,
        leadingContent = { Face(actor, item.type) },
        content = {
            RunsText(
                if (filter == null) {
                    noticeText(item.type, item.account, group.otherActors)
                } else {
                    listOf(TextRun(stringResource(R.string.notifications_filtered, filter)))
                },
                actor?.emojis.orEmpty(),
                style = MaterialTheme.typography.bodyLarge
                    .copy(fontWeight = if (read) FontWeight.Normal else FontWeight.Bold),
            )
        },
        supportingContent = if (filter != null) {
            null
        } else {
            { Contents(context, item, requests, model, social) }
        },
        trailingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(relativeTime(item.createdAt), style = MaterialTheme.typography.labelMedium)
                if (!read) UnreadDot()
                OverflowMenu(
                    listOf(
                        MenuAction(
                            stringResource(R.string.notifications_dismiss),
                            Icons.Outlined.Delete,
                            onClick = dismiss,
                        ),
                    ),
                    actor?.let { person ->
                        reportAction(
                            context,
                            ReportTarget.Person(person, item.post?.takeIf { it.author.id == person.id }),
                        )
                    }.orEmpty(),
                )
            }
        },
    )
}

@Composable
private fun UnreadDot() {
    val label = stringResource(R.string.notifications_unread)
    Box(
        Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape)
            .semantics { contentDescription = label },
    )
}

/** The picture of who did it with what they did on its corner; what happened alone when nobody is named. */
@Composable
private fun Face(account: Account?, type: String) {
    if (account == null) {
        Box(
            Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(iconOf(type), null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        return
    }
    Box(Modifier.size(44.dp)) {
        Avatar(account.avatar)
        Box(
            Modifier.align(Alignment.BottomEnd).size(22.dp)
                .background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(iconOf(type), null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onPrimary) }
    }
}

private fun iconOf(type: String): ImageVector = when (type) {
    "mention" -> Icons.Filled.AlternateEmail

    "favourite" -> Icons.Filled.Star

    "boost" -> Icons.Filled.Repeat

    "follow", "follow_request" -> Icons.Filled.PersonAdd

    "follow_accepted" -> Icons.Outlined.HowToReg

    "quote" -> Icons.Outlined.FormatQuote

    "reaction" -> Icons.Outlined.AddReaction

    "status", "event_board_posted", "scheduled_status_failed" -> Icons.Outlined.PostAdd

    "poll_closed" -> Icons.Outlined.Poll

    "reply_request" -> Icons.AutoMirrored.Outlined.Reply

    "boost_request", "quote_request", "interaction_accepted", "interaction_rejected" -> Icons.Outlined.TaskAlt

    "announcement", "service_closure", "supporter_service_closure" -> Icons.Outlined.Campaign

    "relationships_severed" -> Icons.Outlined.LinkOff

    "account_moved", "admin_account_moved" -> Icons.Outlined.MoveUp

    "custom_emoji_request_decided", "admin_custom_emoji_request" -> Icons.Outlined.EmojiEmotions

    else -> when {
        "appeal" in type || type.startsWith("moderation") || type.startsWith("report") -> Icons.Outlined.Gavel
        type.startsWith("event") -> Icons.Outlined.Event
        type.startsWith("voice") -> Icons.Outlined.Headphones
        type.startsWith("supporter") -> Icons.Outlined.FavoriteBorder
        type.startsWith("admin") -> Icons.Outlined.ReportProblem
        else -> Icons.Outlined.Notifications
    }
}

@Composable
private fun Contents(
    context: ReaderContext,
    item: NotificationItem,
    requests: NotificationRequests,
    model: NotificationsViewModel,
    social: SocialViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item.details.reaction?.let { ReactionGlyph(it) }
        val lines = noticeLines(item)
        if (lines.isNotEmpty()) {
            Text(lines.joinToString(" · "), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        item.post?.let { PostPreview(it, maxLines = 2) }
        val actor = item.account ?: return@Column
        val waiting = if (item.type == "follow_request") {
            actor.id in requests.follows
        } else {
            item.type.endsWith("_request") && item.details.interactionId in requests.interactions
        }
        // What is decided or followed elsewhere in the list does not draw this row again.
        val decision by remember(model, item.id) { derivedStateOf { model.decisions[item.id] } }
        val deciding by remember(model, context, item) { derivedStateOf { model.deciding(context, item) } }
        when {
            item.type == "follow" -> FollowBack(context, actor, item.id, model, social)

            decision != null -> Text(
                stringResource(if (decision == true) R.string.notifications_done else R.string.notifications_declined),
                style = MaterialTheme.typography.labelLarge,
            )

            waiting -> Decide(item, !deciding) { model.decide(context, item, it) }
        }
    }
}

/** Follows the new follower, unless the reader follows them already, which the notification itself does not tell. */
@Composable
private fun FollowBack(
    context: ReaderContext,
    actor: Account,
    id: String,
    model: NotificationsViewModel,
    social: SocialViewModel,
) {
    val change by pendingAction(context, social, actor.id) { queue ->
        queue.lastOrNull { it.action.id == actor.id && it.action.kind == ActionKind.FOLLOW }
    }
    LaunchedEffect(change?.failed) {
        when (change?.failed) {
            true -> model.decisions.remove(id)
            false -> model.decisions[id] = true
            null -> Unit
        }
    }
    val known by remember(model, actor.id) { derivedStateOf { model.followed[actor.id] } }
    val decided by remember(model, id) { derivedStateOf { model.decisions[id] } }
    val followed = known == true || decided == true || change?.failed == false
    if (followed) {
        Text(stringResource(R.string.notifications_following), style = MaterialTheme.typography.labelLarge)
    } else if (change == null && known == null) {
        val failure = model.followedFailure ?: return
        Text(
            failureMessage(failure),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = { model.retryFollowed(context) }, enabled = !model.checkingFollowed) {
            Text(stringResource(DesignR.string.state_retry))
        }
    } else if (change == null) {
        FilledTonalButton(onClick = {
            social.act(context, SocialAction(ActionKind.FOLLOW, actor.id))
        }) { Text(stringResource(R.string.notifications_follow_back)) }
    }
    FollowFailure(context, actor.id, social)
}

private val DeclineQuestion = rowDialogKind<String>("decline")

/** The question that the rows ask before a request is turned down. */
@Composable
internal fun DeclineQuestion(context: ReaderContext, model: NotificationsViewModel, items: List<NotificationItem>?) =
    RowDialog(DeclineQuestion, items != null, { id -> items?.find { it.id == id } }) { item, close ->
        ConfirmDialog(
            title = stringResource(R.string.notifications_decline_question),
            confirm = stringResource(R.string.notifications_decline),
            destructive = true,
            onConfirm = {
                close()
                model.decide(context, item, false)
            },
            onDismiss = close,
        )
    }

@Composable
private fun Decide(item: NotificationItem, enabled: Boolean, decide: (Boolean) -> Unit) {
    val dialogs = rowDialogs()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { decide(true) }, enabled = enabled) {
            Text(stringResource(R.string.notifications_approve))
        }
        OutlinedButton(onClick = { dialogs.open(DeclineQuestion, item.id) }, enabled = enabled) {
            Text(stringResource(R.string.notifications_decline))
        }
    }
}

/** Everyone of a group, once the reader asks for them. */
@Composable
private fun People(group: NotificationGroup, profile: (String) -> Unit) {
    val people = group.items.mapNotNull { it.account }.distinctBy { it.id }
    if (people.size < 2) return
    var open by rememberSaveable(group.key) { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, Modifier.padding(start = 60.dp)) {
        Text(
            if (open) {
                stringResource(R.string.notifications_show_less)
            } else {
                pluralStringResource(R.plurals.notifications_show_all, people.size, people.size)
            },
        )
    }
    if (open) for (person in people) PersonRow(person) { profile(person.id) }
}

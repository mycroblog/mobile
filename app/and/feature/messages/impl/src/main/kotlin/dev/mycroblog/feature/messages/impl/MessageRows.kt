package dev.mycroblog.feature.messages.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.relativeTime
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ContentRun
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.SocialMessage
import dev.mycroblog.core.model.TextRun
import dev.mycroblog.core.social.PostPreview

/** A conversation: who takes part, its last post in one line, and when that was. */
@Composable
internal fun ConversationRow(
    message: SocialMessage,
    ownId: String,
    enabled: Boolean,
    open: () -> Unit,
    markRead: () -> Unit,
    hide: () -> Unit,
) {
    val people = message.participants
    val weight = if (message.unread) FontWeight.Bold else FontWeight.Normal
    val unread = stringResource(R.string.messages_unread)
    ListItem(
        modifier = Modifier.clickable(onClick = open),
        leadingContent = { Faces(people.ifEmpty { listOf(message.post.author) }) },
        content = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RunsText(
                    names(people) ?: listOf(TextRun(stringResource(R.string.messages_alone))),
                    people.flatMap { it.emojis }.distinctBy { it.shortcode },
                    Modifier.weight(1f),
                    MaterialTheme.typography.bodyLarge.copy(fontWeight = weight),
                    maxLines = 1,
                )
                Text(
                    relativeTime(message.post.createdAt),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        },
        supportingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PostPreview(
                    message.post,
                    Modifier.weight(1f),
                    prefix = if (message.post.author.id == ownId) stringResource(R.string.messages_you) else "",
                    maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = weight),
                )
                if (message.unread) {
                    Box(
                        Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape)
                            .semantics { contentDescription = unread },
                    )
                }
            }
        },
        trailingContent = {
            OverflowMenu(
                buildList {
                    if (message.unread) {
                        add(
                            MenuAction(
                                stringResource(R.string.messages_read),
                                Icons.Outlined.MarkEmailRead,
                                enabled,
                                onClick = markRead,
                            ),
                        )
                    }
                    add(
                        MenuAction(
                            stringResource(R.string.messages_hide),
                            Icons.Outlined.VisibilityOff,
                            enabled,
                            onClick = hide,
                        ),
                    )
                },
            )
        },
    )
}

private fun names(people: List<Account>): List<ContentRun>? {
    if (people.isEmpty()) return null
    return people.flatMapIndexed { index, person ->
        if (index == 0) person.displayName else listOf(TextRun(", ")) + person.displayName
    }
}

/** One face, or the first two of a group on top of each other in the same room. */
@Composable
private fun Faces(people: List<Account>) {
    if (people.size == 1) {
        Avatar(people.first().avatar)
        return
    }
    Box(Modifier.size(40.dp)) {
        Avatar(people[1].avatar, Modifier.align(Alignment.TopEnd), size = 28.dp)
        Avatar(
            people[0].avatar,
            Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface, CircleShape)
                .padding(2.dp),
            size = 26.dp,
        )
    }
}

/** A message that waits in the queue, or that could not be sent, with the ways out of it. */
@Composable
internal fun UnsentRow(post: OutgoingPost, edit: () -> Unit, retry: () -> Unit, discard: () -> Unit) {
    var asking by rememberSaveable(post.id) { mutableStateOf(false) }
    val failure = post.failure
    Column {
        ListItem(
            leadingContent = {
                if (failure == null) {
                    Icon(Icons.Outlined.Schedule, null)
                } else {
                    Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                }
            },
            overlineContent = {
                Text(stringResource(if (failure == null) R.string.messages_sending else R.string.messages_unsent))
            },
            content = {
                Text(
                    post.draft.spoilerText.ifBlank { post.draft.text }
                        .ifBlank { stringResource(R.string.messages_media) },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.merge(TextStyle(textDirection = TextDirection.Content)),
                )
            },
            supportingContent = failure?.let {
                {
                    Text(
                        post.reason ?: stringResource(it.reason),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
        if (failure != null) {
            FlowRow(Modifier.fillMaxWidth().padding(start = 44.dp, end = 16.dp)) {
                if (failure != PostFailure.DRAFT) {
                    TextButton(onClick = retry) { Text(stringResource(R.string.messages_retry)) }
                }
                TextButton(onClick = edit) { Text(stringResource(R.string.messages_edit)) }
                TextButton(onClick = { asking = true }) { Text(stringResource(R.string.messages_discard)) }
            }
        }
        HorizontalDivider()
    }
    if (asking) {
        ConfirmDialog(
            title = stringResource(R.string.messages_discard_question),
            confirm = stringResource(R.string.messages_discard),
            destructive = true,
            onConfirm = {
                asking = false
                discard()
            },
            onDismiss = { asking = false },
        )
    }
}

private val PostFailure.reason: Int
    get() = when (this) {
        PostFailure.EXPIRED -> R.string.messages_expired
        PostFailure.SIGN_IN -> R.string.messages_sign_in
        PostFailure.REJECTED -> R.string.messages_rejected
        PostFailure.DRAFT -> R.string.messages_recovered
        PostFailure.MEDIA -> R.string.messages_failed_media
    }

@Composable
internal fun UnsentFailure() {
    Text(
        stringResource(R.string.messages_queue_failed),
        Modifier.padding(16.dp),
        color = MaterialTheme.colorScheme.error,
    )
}

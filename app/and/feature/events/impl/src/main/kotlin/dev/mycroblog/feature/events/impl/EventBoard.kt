package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

private val DiscardQuestion = rowDialogKind<String>("discard")

/** The posts between the organizers and those who come. */
@Composable
internal fun EventScreen.Board(id: String) {
    val feed = EventFeed(EventSection.BOARD, id)
    val page = page(feed)
    val event = event(id)
    val flow = remember(id) { model.waiting(id) }
    val waiting by flow.collectAsStateWithLifecycle()
    // A post that left the queue is on the board now.
    var before by remember { mutableIntStateOf(0) }
    LaunchedEffect(waiting.size) {
        if (waiting.size < before) model.refresh(feed, pulled = false)
        before = waiting.size
    }
    RowDialog(DiscardQuestion) { post, close ->
        ConfirmDialog(
            title = stringResource(R.string.event_discard_title),
            confirm = stringResource(R.string.event_discard),
            onConfirm = {
                close()
                model.discard(post)
            },
            onDismiss = close,
            destructive = true,
        )
    }
    val writes = event?.boardWritable == true
    val compose = { recovery: OutgoingPost? ->
        navigate(
            ComposeKey(
                reader.origin,
                checkNotNull(reader.accountId),
                replyId = recovery?.replyId,
                recoveryId = recovery?.let { "unsent:${it.id}" },
                eventId = id,
            ),
        )
    }
    EventFrame(
        R.string.event_board,
        button = {
            if (writes) {
                ExtendedFloatingActionButton(
                    modifier = Modifier.besideReading(),
                    text = { Text(stringResource(R.string.event_post)) },
                    icon = { Icon(Icons.Outlined.Edit, null) },
                    onClick = { compose(null) },
                )
            }
        },
    ) {
        EventRows(
            feed,
            page,
            page.posts.size + waiting.size,
            EmptyFeed(
                stringResource(R.string.event_board_empty),
                Icons.Outlined.Forum,
                stringResource(R.string.event_board_note),
            ),
            if (writes) BUTTON_SPACE else 16,
        ) {
            items(waiting, key = { "waiting:${it.id}" }) { post -> WaitingPost(post) { compose(post) } }
            items(page.posts, key = { it.id }) { post ->
                SocialPost(
                    post,
                    { navigate(ThreadKey(reader, it)) },
                    { target, index -> navigate(MediaViewerKey(reader, target, index)) },
                    reader,
                )
            }
        }
    }
}

/** A post on its way to the board, or one that did not get there. */
@Composable
private fun EventScreen.WaitingPost(post: OutgoingPost, edit: () -> Unit) {
    val failed = post.failure != null
    val enabled = post.id !in model.pending
    val dialogs = rowDialogs()
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp)) {
        Row {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(if (failed) R.string.event_failed else R.string.event_sending),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (post.draft.text.isNotBlank()) {
                    Text(post.draft.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val files = post.draft.media.size
                if (files > 0) Text(pluralStringResource(R.plurals.event_files, files, files))
                post.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (!failed) Progress(post.progress)
            }
            if (failed) {
                OverflowMenu(
                    listOf(
                        MenuAction(
                            stringResource(R.string.event_discard),
                            enabled = enabled,
                            destructive = true,
                        ) { dialogs.open(DiscardQuestion, post.id) },
                    ),
                )
            } else {
                IconButton({ model.cancel(post) }, enabled = enabled) {
                    Icon(Icons.Outlined.Cancel, stringResource(R.string.event_stop_sending))
                }
            }
        }
        if (failed) {
            Row(Modifier.align(Alignment.End)) {
                TextButton(edit) { Text(stringResource(R.string.event_edit_post)) }
                // A post that was stopped is a draft again, which its editor sends.
                if (post.failure != PostFailure.DRAFT) {
                    TextButton({ model.retry(post) }, enabled = enabled) { Text(stringResource(R.string.event_retry)) }
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun Progress(sent: Float?) {
    if (sent == null || sent >= 1f) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator({ sent }, Modifier.fillMaxWidth())
    }
}

package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostPoll
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.social.ReportButton
import dev.mycroblog.core.social.ShareLink
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialViewModel

@Composable
internal fun PendingActions(context: ReaderContext, model: SocialViewModel = hiltViewModel()) {
    val pending by remember(context) { model.pending(context) }.collectAsStateWithLifecycle(emptyList())
    if (pending.isEmpty()) return
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 140.dp)) {
        items(pending, key = { it.id }) { item -> PendingRow(context, item, model) }
    }
}

@Composable
private fun PendingRow(context: ReaderContext, item: PendingAction, model: SocialViewModel) {
    val label = when (item.action.kind) {
        ActionKind.FAVOURITE -> R.string.action_favourite
        ActionKind.UNFAVOURITE -> R.string.action_unfavourite
        ActionKind.FOLLOW -> R.string.action_follow
        else -> R.string.action_unfollow
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        val status = if (item.failed) R.string.compose_unsent else R.string.compose_sending
        Text(stringResource(label) + " · " + stringResource(status))
        if (item.failed) {
            item.reason?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row {
                TextButton(onClick = { model.resolve(context, item.id, true) }) {
                    Text(stringResource(R.string.compose_retry))
                }
                TextButton(onClick = { model.resolve(context, item.id, false) }) {
                    Text(stringResource(R.string.compose_discard))
                }
            }
        }
    }
}

@Composable
internal fun PostActions(
    context: ReaderContext,
    item: TimelinePost,
    contentOpen: Boolean,
    profile: (String) -> Unit,
    board: (String) -> Unit,
    open: (String) -> Unit,
    quote: (String) -> Unit,
    model: SocialViewModel = hiltViewModel(),
) {
    val post = item.post
    val own = post.accountId == context.accountId
    val queue by remember(context) { model.pending(context) }.collectAsStateWithLifecycle(emptyList())
    val pending = queue.find {
        it.action.id == post.id && (it.action.kind == ActionKind.FAVOURITE || it.action.kind == ActionKind.UNFAVOURITE)
    }
    val favourite = if (pending != null &&
        !pending.failed
    ) {
        pending.action.kind == ActionKind.FAVOURITE
    } else {
        post.favourited
    }
    var dialog by rememberSaveable(post.id) { mutableStateOf<ActionKind?>(null) }
    fun act(kind: ActionKind) = model.act(context, SocialAction(kind, post.id))
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        SocialError(model.writeFailure)
        if (pending?.failed == true) PendingRow(context, pending, model)
        if (contentOpen || !item.contentHidden) {
            post.poll?.let { poll ->
                Poll(poll, !own && !model.writing) { choices ->
                    model.act(context, SocialAction(ActionKind.VOTE, post.id, pollId = poll.id, choices = choices))
                }
            }
        }
        FlowRow {
            if (contentOpen || !item.contentHidden) post.url?.let { ShareLink(it) }
            TextButton(onClick = { profile(post.accountId) }) { Text(stringResource(R.string.action_profile)) }
            Action(if (favourite) R.string.action_unfavourite else R.string.action_favourite, model) {
                act(if (favourite) ActionKind.UNFAVOURITE else ActionKind.FAVOURITE)
            }
            val boosted = post.boosted || post.pendingBoost
            if (post.pendingBoost || post.pendingApproval) Text(stringResource(R.string.compose_pending))
            if (boosted || post.canBoost(context.accountId)) {
                Action(if (boosted) R.string.action_unboost else R.string.action_boost, model) {
                    act(if (boosted) ActionKind.UNBOOST else ActionKind.BOOST)
                }
            }
            val event = post.eventId
            if (event != null) {
                TextButton(onClick = { board(event) }) { Text(stringResource(R.string.action_board)) }
            } else {
                Action(if (post.bookmarked) R.string.action_unbookmark else R.string.action_bookmark, model) {
                    act(if (post.bookmarked) ActionKind.UNBOOKMARK else ActionKind.BOOKMARK)
                }
            }
            PostMoreActions(
                context, post, own, contentOpen || !item.contentHidden, pending == null, model, profile, open, quote,
            )
            if (own) {
                if (post.poll == null && post.omittedMediaCount == 0 && post.article == null) {
                    Action(R.string.action_edit, model) { dialog = ActionKind.EDIT }
                }
                Action(R.string.action_delete, model) { dialog = ActionKind.DELETE }
            } else {
                Action(R.string.action_mute_author, model) {
                    dialog = ActionKind.MUTE
                }
                dev.mycroblog.core.social.MuteServerButton(context, item.author)
                Action(R.string.action_block_author, model) { dialog = ActionKind.BLOCK }
                ReportButton(context, ReportTarget.Person(item.author, item))
            }
        }
    }
    dialog?.let { kind ->
        if (kind == ActionKind.MUTE) {
            dev.mycroblog.core.social.AccountMuteDialog(context, item.author, model) { dialog = null }
        } else if (kind == ActionKind.BLOCK) {
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(stringResource(R.string.action_block_question)) },
                confirmButton = {
                    TextButton(onClick = {
                        dialog = null
                        model.act(context, SocialAction(ActionKind.BLOCK, item.author.id))
                    }) { Text(stringResource(R.string.action_block_author)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = null }) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        } else {
            Confirm(context, model, kind, item) { dialog = null }
        }
    }
}

@Composable
private fun Action(label: Int, model: SocialViewModel, click: () -> Unit) {
    TextButton(onClick = click, enabled = !model.writing) { Text(stringResource(label)) }
}

@Composable
private fun Poll(poll: PostPoll, enabled: Boolean, vote: (List<Int>) -> Unit) {
    var selected by rememberSaveable(poll.id) { mutableStateOf(listOf<Int>()) }
    val canVote = enabled && !poll.voted && !poll.expired
    poll.options.forEachIndexed { index, option ->
        FilterChip(
            selected = option.chosen || index in selected,
            enabled = canVote,
            onClick = {
                selected = when {
                    index in selected -> selected - index
                    poll.multiple -> selected + index
                    else -> listOf(index)
                }
            },
            label = { Text(listOfNotNull(option.title, option.votes).joinToString(" · ")) },
        )
    }
    if (canVote) {
        Button(onClick = {
            vote(selected)
        }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.action_vote)) }
    } else if (poll.expired) {
        Text(stringResource(R.string.action_closed))
    }
}

@Composable
private fun Confirm(
    context: ReaderContext,
    model: SocialViewModel,
    kind: ActionKind,
    item: TimelinePost,
    close: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf<String?>(if (kind == ActionKind.EDIT) null else "") }
    var failed by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(item.post.id, kind) {
        if (text == null) {
            text = model.source(context, item.post.id)
            failed = text == null
        }
    }
    LaunchedEffect(submitted, model.writing) {
        if (submitted && !model.writing && model.writeFailure == null) close()
    }
    val label = when (kind) {
        ActionKind.DELETE -> R.string.action_delete
        else -> R.string.action_edit
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(label)) },
        text = {
            Column {
                if (kind == ActionKind.DELETE) {
                    Text(stringResource(R.string.action_delete_question))
                } else if (failed) {
                    Text(stringResource(R.string.compose_read_error))
                } else {
                    val field = R.string.compose_body
                    OutlinedTextField(
                        value = text.orEmpty(),
                        onValueChange = { text = it },
                        enabled = text != null && !model.writing,
                        label = { Text(stringResource(field)) },
                        minLines = 3,
                        maxLines = 8,
                    )
                }
                SocialError(model.writeFailure)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !model.writing && (kind == ActionKind.DELETE || !text.isNullOrBlank()),
                onClick = {
                    submitted = true
                    model.act(context, SocialAction(kind, item.post.id, text.orEmpty(), accountId = item.author.id))
                },
            ) { Text(stringResource(if (kind == ActionKind.EDIT) R.string.action_save else label)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

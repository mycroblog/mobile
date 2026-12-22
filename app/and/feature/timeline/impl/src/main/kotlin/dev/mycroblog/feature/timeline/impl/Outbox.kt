package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.DeliveryKind
import dev.mycroblog.core.model.DraftMedia
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.social.message
import dev.mycroblog.feature.timeline.api.ComposeKey
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** What waits to reach the server, and what did not. A tapped favourite shows on its own button, unless it failed. */
data class OutboxState(val posts: List<OutgoingPost> = emptyList(), val actions: List<PendingAction> = emptyList()) {
    val sending: Int get() = posts.count { it.failure == null }
    val failed: Int get() = posts.count { it.failure != null } + actions.size
    val empty: Boolean get() = posts.isEmpty() && actions.isEmpty()

    /** How much of the attachments on their way has been sent, or null when none are. */
    val progress: Float?
        get() = posts.mapNotNull { it.progress }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
}

@HiltViewModel
class OutboxViewModel @Inject constructor(
    private val outbox: PostOutbox,
    private val actions: SocialActions,
    val moderation: Moderation,
) : ViewModel() {
    var failed by mutableStateOf(false)
        private set

    /** The board of an event shows its own posts. */
    fun observe(context: ReaderContext): Flow<OutboxState> =
        combine(outbox.observe(context), actions.pending(context)) { posts, pending ->
            OutboxState(posts.filter { it.draft.eventId == null }, pending.filter { it.failed })
        }

    /** The copy on this device of an attachment, for its picture. */
    fun file(context: ReaderContext, media: DraftMedia) = outbox.file(context, media)

    fun retry(context: ReaderContext, post: OutgoingPost) = change { outbox.retry(context, post.id) }
    fun cancel(context: ReaderContext, post: OutgoingPost) = change { outbox.cancel(context, post.id) }
    fun discard(context: ReaderContext, post: String) = change { outbox.discard(context, post) }
    fun retry(context: ReaderContext, action: PendingAction) = change { actions.retry(context, action.id) }
    fun discard(context: ReaderContext, action: PendingAction) = change { actions.discard(context, action.id) }

    private fun change(block: suspend () -> Unit) {
        viewModelScope.launch {
            failed = false
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
}

/** One line under the app bar while something is on its way or was not sent. It opens the list of what that is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Outbox(context: ReaderContext, edit: (ComposeKey) -> Unit, viewModel: OutboxViewModel = hiltViewModel()) {
    val flow = remember(context, viewModel) { viewModel.observe(context) }
    val stored by flow.collectAsStateWithLifecycle(null)
    var open by rememberSaveable { mutableStateOf(false) }
    OutgoingDialogs(context, viewModel)
    val state = stored ?: return
    LaunchedEffect(state.empty) { if (state.empty) open = false }
    if (state.empty) return
    val failed = state.failed > 0
    Surface(
        { open = true },
        Modifier.fillMaxWidth(),
        color = if (failed) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
    ) {
        Column {
            Row(
                Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (failed) Icons.Outlined.ErrorOutline else Icons.AutoMirrored.Outlined.Send, null)
                Text(
                    if (failed) {
                        pluralStringResource(R.plurals.outbox_failed, state.failed, state.failed)
                    } else {
                        pluralStringResource(R.plurals.outbox_sending, state.sending, state.sending)
                    },
                    Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge,
                )
                Icon(Icons.Outlined.ExpandLess, stringResource(R.string.outbox_open))
            }
            if (state.sending > 0) Progress(state.progress)
        }
    }
    if (!open) return
    ModalBottomSheet({ open = false }, sheetState = rememberModalBottomSheetState()) {
        LazyColumn {
            item { SectionHeader(stringResource(R.string.outbox_title)) }
            if (viewModel.failed) {
                item {
                    Text(
                        stringResource(R.string.compose_queue_error),
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            items(state.posts, key = { it.id }) { post ->
                OutgoingRow(context, post, viewModel, { key ->
                    open = false
                    edit(key)
                })
                HorizontalDivider()
            }
            items(state.actions, key = { it.id }) { action -> FailedAction(context, action, viewModel) }
        }
    }
}

@Composable
private fun Progress(sent: Float?) {
    // Past its files a post waits for the server, which does not say how far it is.
    if (sent == null || sent >= 1f) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator({ sent }, Modifier.fillMaxWidth())
    }
}

private val DeliveryKind.label: Int
    get() = when (this) {
        DeliveryKind.PUBLISH -> R.string.compose_sending
        DeliveryKind.SAVE -> R.string.outbox_saving
        DeliveryKind.SCHEDULE -> R.string.outbox_scheduling
        DeliveryKind.EDIT -> R.string.outbox_editing
        DeliveryKind.DELETE_DRAFT -> R.string.outbox_deleting
    }

/** The refusal to appeal against, with the text of its post. */
@Serializable
private data class Appealing(val refusal: String, val text: String)

private val DiscardQuestion = rowDialogKind<String>("discard")
private val AppealForm = rowDialogKind<Appealing>("appeal")

/** What the rows of the queue open. */
@Composable
internal fun OutgoingDialogs(context: ReaderContext, viewModel: OutboxViewModel) {
    RowDialog(DiscardQuestion) { post, close ->
        ConfirmDialog(
            title = stringResource(R.string.outbox_discard_title),
            message = stringResource(R.string.outbox_discard_message),
            confirm = stringResource(R.string.compose_discard),
            destructive = true,
            onConfirm = {
                close()
                viewModel.discard(context, post)
            },
            onDismiss = close,
        )
    }
    RowDialog(AppealForm) { about, close ->
        AppealDialog(viewModel.moderation, context, about.refusal, about.text, close)
    }
}

/** One post of the queue: how far it is and a way to stop it, or why it was not sent and what to do about it. */
@Composable
internal fun OutgoingRow(
    context: ReaderContext,
    post: OutgoingPost,
    viewModel: OutboxViewModel,
    edit: (ComposeKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val failure = post.failure
    val dialogs = rowDialogs()
    // A draft to delete is not one to write on.
    val editable = failure != null && post.delivery.kind != DeliveryKind.DELETE_DRAFT
    val open = {
        edit(
            ComposeKey(
                context.origin,
                checkNotNull(context.accountId),
                replyId = post.replyId,
                recoveryId = "unsent:${post.id}",
            ),
        )
    }
    Column(
        modifier.fillMaxWidth().then(if (editable) Modifier.clickable(onClick = open) else Modifier)
            .padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            post.draft.media.firstOrNull()?.let { media ->
                Box(Modifier.size(56.dp)) { AttachmentThumbnail(media, viewModel.file(context, media)) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(if (failure == null) post.delivery.kind.label else R.string.compose_unsent),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (failure == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
                Text(draftExcerpt(post.draft), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (failure == null) {
                    Progress(post.progress)
                } else {
                    Text(
                        post.reason?.takeIf { failure == PostFailure.REJECTED } ?: stringResource(failure.message),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (failure == null) {
                IconButton({ viewModel.cancel(context, post) }) {
                    Icon(Icons.Outlined.Cancel, stringResource(R.string.outbox_cancel))
                }
            } else {
                OverflowMenu(
                    listOfNotNull(
                        post.draft.refusalId?.let {
                            MenuAction(stringResource(R.string.compose_appeal)) {
                                dialogs.open(AppealForm, Appealing(it, post.draft.text))
                            }
                        },
                        MenuAction(stringResource(R.string.compose_discard), destructive = true) {
                            dialogs.open(DiscardQuestion, post.id)
                        },
                    ),
                )
            }
        }
        if (failure != null) {
            Row(Modifier.align(Alignment.End)) {
                if (editable) TextButton(open) { Text(stringResource(R.string.drafts_edit)) }
                // A draft was never sent, and a changed server draft has to be looked at first.
                if (failure != PostFailure.DRAFT && failure != PostFailure.CONFLICT &&
                    failure != PostFailure.SCHEDULE
                ) {
                    TextButton({ viewModel.retry(context, post) }) { Text(stringResource(R.string.compose_retry)) }
                }
            }
        }
    }
}

@Composable
private fun FailedAction(context: ReaderContext, item: PendingAction, viewModel: OutboxViewModel) {
    val label = when (item.action.kind) {
        ActionKind.FAVOURITE -> R.string.action_favourite
        ActionKind.UNFAVOURITE -> R.string.action_unfavourite
        ActionKind.FOLLOW -> R.string.action_follow
        else -> R.string.action_unfollow
    }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 4.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        Text(
            item.reason ?: stringResource(R.string.outbox_action_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        Row(Modifier.align(Alignment.End)) {
            TextButton({ viewModel.discard(context, item) }) { Text(stringResource(R.string.compose_discard)) }
            TextButton({ viewModel.retry(context, item) }) { Text(stringResource(R.string.compose_retry)) }
        }
    }
}

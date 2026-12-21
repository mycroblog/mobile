package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.PostFailure
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.feature.timeline.api.ComposeKey
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class OutboxViewModel @Inject constructor(
    private val outbox: PostOutbox,
    val moderation: dev.mycroblog.core.model.Moderation,
) : ViewModel() {
    var failed by mutableStateOf(false)
        private set

    fun observe(context: ReaderContext) = outbox.observe(context)

    fun resolve(context: ReaderContext, id: String, retry: Boolean) {
        viewModelScope.launch {
            failed = false
            try {
                if (retry) outbox.retry(context, id) else outbox.discard(context, id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
}

/** Pending entries disappear as the server's posts replace them. Never disclose a warned body in the queue. */
@Composable
internal fun Outbox(
    context: ReaderContext,
    replyId: String? = null,
    edit: (ComposeKey) -> Unit,
    viewModel: OutboxViewModel = hiltViewModel(),
) {
    val flow = remember(context, viewModel) { viewModel.observe(context) }
    val queue by flow.collectAsStateWithLifecycle(emptyList())
    val shown = queue.filter { it.draft.eventId == null && (replyId == null || it.replyId == replyId) }
    if (replyId == null) PendingActions(context)
    if (shown.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 190.dp)) {
            if (viewModel.failed) item { Text(stringResource(R.string.compose_queue_error)) }
            items(shown, key = { it.id }) { item ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val failure = item.failure
                    Text(
                        stringResource(if (failure == null) R.string.compose_sending else R.string.compose_unsent),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(item.draft.spoilerText.ifBlank { item.draft.text }, maxLines = 2)
                    if (failure != null) {
                        val reason = when (failure) {
                            PostFailure.EXPIRED -> R.string.compose_expired
                            PostFailure.SIGN_IN -> R.string.compose_sign_in
                            PostFailure.REJECTED -> R.string.compose_rejected
                            PostFailure.DRAFT -> R.string.compose_recovered
                            PostFailure.MEDIA -> R.string.compose_failed_media
                        }
                        SelectionContainer {
                            Text(item.reason ?: stringResource(reason), color = MaterialTheme.colorScheme.error)
                        }
                        FlowRow {
                            TextButton(onClick = {
                                edit(
                                    ComposeKey(
                                        context.origin,
                                        checkNotNull(context.accountId),
                                        replyId = item.replyId,
                                        recoveryId = "unsent:${item.id}",
                                    ),
                                )
                            }) { Text(stringResource(R.string.drafts_edit)) }
                            item.draft.refusalId?.let { decision ->
                                Appeal(viewModel.moderation, context, decision, item.draft.text)
                            }
                            if (failure !=
                                PostFailure.DRAFT
                            ) {
                                TextButton(onClick = { viewModel.resolve(context, item.id, true) }) {
                                    Text(stringResource(R.string.compose_retry))
                                }
                            }
                            TextButton(onClick = { viewModel.resolve(context, item.id, false) }) {
                                Text(stringResource(R.string.compose_discard))
                            }
                        }
                    }
                }
            }
        }
    }
}

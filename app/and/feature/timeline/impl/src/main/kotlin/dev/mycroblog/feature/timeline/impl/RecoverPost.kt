package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.feature.timeline.api.ComposeKey
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltViewModel
internal class RedraftModel @Inject constructor(
    private val composer: ComposerSource,
    private val outbox: PostOutbox,
    private val actions: SocialActions,
) : ViewModel() {
    suspend fun replace(reader: ReaderContext, id: String): ComposeKey {
        val (reply, draft) = composer.redraft(reader, id)
        val key = outbox.redraft(reader, reply, draft.copy(sharedAudience = draft.visibility))
        check(actions.act(reader, SocialAction(ActionKind.DELETE, id)) == TimelineLoad.Loaded)
        return ComposeKey(reader.origin, checkNotNull(reader.accountId), replyId = reply, recoveryId = key)
    }
}

@Composable
internal fun RedraftDialog(context: ReaderContext, id: String, edit: (ComposeKey) -> Unit, close: () -> Unit) {
    val model = hiltViewModel<RedraftModel>()
    // The deletion goes on when the screen of the deleted post closes.
    RecoveryDialog(
        R.string.compose_redraft,
        R.string.compose_redraft_confirm,
        R.string.compose_redraft_failed,
        model.viewModelScope,
        close,
    ) { _, _ -> edit(model.replace(context, id)) }
}

@Composable
internal fun AppealDialog(
    moderation: Moderation,
    context: ReaderContext,
    decision: String,
    text: String,
    close: () -> Unit,
) {
    var sent by rememberSaveable { mutableStateOf(false) }
    if (sent) {
        AlertDialog(
            onDismissRequest = close,
            text = { Text(stringResource(R.string.compose_appealed)) },
            confirmButton = { TextButton(close) { Text(stringResource(android.R.string.ok)) } },
        )
        return
    }
    RecoveryDialog(
        R.string.compose_appeal,
        R.string.compose_appeal_confirm,
        R.string.drafts_failed,
        rememberCoroutineScope(),
        close,
        comment = true,
    ) { reason, key ->
        moderation.appealRefusal(context, decision, text, reason, key)
        sent = true
    }
}

@Composable
private fun RecoveryDialog(
    label: Int,
    message: Int,
    error: Int,
    scope: CoroutineScope,
    close: () -> Unit,
    comment: Boolean = false,
    submit: suspend (String, String) -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    val key = rememberSaveable(reason) { UUID.randomUUID().toString() }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(message))
                if (comment) {
                    OutlinedTextField(
                        reason,
                        { reason = it },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.compose_reason)) },
                    )
                }
                if (failed) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (!comment || reason.isNotBlank()), onClick = {
                busy = true
                failed = false
                scope.launch {
                    try {
                        submit(reason.trim(), key)
                        if (!comment) close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(label)) }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !busy) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

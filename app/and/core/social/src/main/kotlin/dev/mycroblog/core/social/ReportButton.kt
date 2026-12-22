package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportDraft
import dev.mycroblog.core.model.ReportReason
import dev.mycroblog.core.model.ReportRule
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.Reports
import dev.mycroblog.core.model.TimelinePost
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class ReportModel @Inject constructor(val service: Reports) : ViewModel()

private val ReportTarget.label: Int
    get() = when (this) {
        is ReportTarget.Event -> R.string.report_event
        is ReportTarget.Voice -> R.string.report_voice
        is ReportTarget.Person -> if (post == null) R.string.report_account else R.string.report_post
    }

@Composable
fun ReportButton(context: ReaderContext, target: ReportTarget) {
    if (context.accountId == null || context.accountId == target.accountId) return
    var open by remember(context, target.accountId) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(target.label)) }
    if (open) ReportDialog(context, target) { open = false }
}

/** The report form for a screen that offers it from a menu. */
@Composable
fun ReportDialog(context: ReaderContext, target: ReportTarget, close: () -> Unit) =
    ReportDialog(context, target, stringResource(target.label), hiltViewModel<ReportModel>().service, close)

@Composable
private fun ReportDialog(
    context: ReaderContext,
    target: ReportTarget,
    label: String,
    service: Reports,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(ReportDraft(target)) }
    val token = remember(draft) { UUID.randomUUID().toString() }
    var sending by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var rules by remember { mutableStateOf<List<ReportRule>?>(null) }
    var retry by remember { mutableStateOf(0) }
    var unavailable by remember { mutableStateOf(false) }
    LaunchedEffect(retry) {
        unavailable = false
        try {
            rules = service.rules(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            unavailable = true
        }
    }
    AlertDialog(
        onDismissRequest = { if (!sending) close() },
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(target.title)
                if (sent) {
                    Text(stringResource(R.string.report_success))
                    return@Column
                }
                Text(stringResource(R.string.report_privacy))
                if (unavailable) {
                    TextButton(onClick = { retry++ }) { Text(stringResource(R.string.report_reload)) }
                }
                for (reason in ReportReason.entries) {
                    if (reason == ReportReason.VIOLATION && rules.isNullOrEmpty()) continue
                    val title = when (reason) {
                        ReportReason.SPAM -> R.string.report_spam
                        ReportReason.LEGAL -> R.string.report_legal
                        ReportReason.VIOLATION -> R.string.report_violation
                        ReportReason.OTHER -> R.string.report_other
                    }
                    FilterChip(
                        selected = draft.reason == reason,
                        enabled = !sending,
                        onClick = {
                            if (reason !=
                                draft.reason
                            ) {
                                draft = draft.copy(reason = reason, rules = emptySet())
                            }
                        },
                        label = { Text(stringResource(title)) },
                    )
                }
                if (draft.reason == ReportReason.VIOLATION) {
                    for (rule in rules.orEmpty()) {
                        SelectEvidence(
                            rule.id,
                            listOfNotNull(rule.text, rule.hint).joinToString("\n"),
                            draft.rules,
                            !sending,
                        ) {
                            draft = draft.copy(rules = it)
                        }
                    }
                }
                if (target is ReportTarget.Person) {
                    ReportEvidence(target, context, service, draft.posts, !sending) { draft = draft.copy(posts = it) }
                    target.remote?.let { domain ->
                        CheckOption(stringResource(R.string.report_forward, domain), draft.forward, !sending) {
                            draft = draft.copy(forward = it)
                        }
                    }
                }
                OutlinedTextField(
                    value = draft.comment,
                    onValueChange = { draft = draft.copy(comment = it) },
                    label = { Text(stringResource(R.string.report_comment)) },
                    enabled = !sending,
                    minLines = 2,
                    maxLines = 6,
                    isError = draft.comment.codePointCount(0, draft.comment.length) > 1000,
                )
                if (failure) Text(stringResource(R.string.report_error))
            }
        },
        confirmButton = {
            if (sent) {
                TextButton(onClick = close) { Text(stringResource(android.R.string.ok)) }
            } else {
                TextButton(enabled = !sending && draft.valid(), onClick = {
                    sending = true
                    failure = false
                    scope.launch {
                        try {
                            service.submit(context, draft, token)
                            sent = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failure = true
                        } finally {
                            sending = false
                        }
                    }
                }) { Text(stringResource(R.string.report_submit)) }
            }
        },
        dismissButton = {
            if (!sent) TextButton(onClick = close, enabled = !sending) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
private fun ReportEvidence(
    person: ReportTarget.Person,
    context: ReaderContext,
    service: Reports,
    selection: Set<String>,
    enabled: Boolean,
    update: (Set<String>) -> Unit,
) {
    var posts by remember { mutableStateOf(listOfNotNull(person.post)) }
    var next by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    for (item in posts) {
        SelectEvidence(item.post.id, item.reportLabel(), selection, enabled, update)
    }
    if (failed) Text(stringResource(R.string.report_load_error))
    if (more) {
        TextButton(enabled = enabled && !loading, onClick = {
            loading = true
            failed = false
            scope.launch {
                try {
                    val page = service.posts(context, person.accountId, next)
                    posts = (posts + page.posts).distinctBy { it.post.id }
                    next = page.next
                    more = next != null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally {
                    loading = false
                }
            }
        }) { Text(stringResource(R.string.report_include)) }
    }
}

private fun TimelinePost.reportLabel() = post.filterLabel ?: contentWarning?.plain()
    ?: content.joinToString(" ") { it.runs.plain() }.ifBlank { post.id }.take(150)

@Composable
private fun SelectEvidence(
    id: String,
    title: String,
    selected: Set<String>,
    enabled: Boolean,
    update: (Set<String>) -> Unit,
) {
    CheckOption(title, id in selected, enabled && (id in selected || selected.size < 20)) {
        update(if (it) selected + id else selected - id)
    }
}

@Composable
private fun CheckOption(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, null, enabled = enabled)
        Text(label)
    }
}

package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.AppealResult
import dev.mycroblog.core.model.Moderation
import dev.mycroblog.core.model.ModerationDecision
import dev.mycroblog.core.model.ModerationFailure
import dev.mycroblog.core.model.ModerationPage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.social.SocialError
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class ModerationViewModel @Inject constructor(val service: Moderation) : ViewModel()

private fun formatted(time: Long): String = DateFormat.getDateTimeInstance().format(Date(time))

private fun Exception.failure(): TimelineFailure = when (this) {
    is CancellationException -> throw this
    is ModerationFailure -> failure
    else -> TimelineFailure.Unexpected
}

@Composable
private fun AccountStatusLink(context: ReaderContext, error: TimelineFailure?, action: String? = null) {
    if (error !is TimelineFailure.Problem && error != TimelineFailure.NotOffered && error != TimelineFailure.NoAnswer) {
        return
    }
    val handler = LocalUriHandler.current
    val root = context.origin.trimEnd('/') + "/settings/account/status"
    val url = if (action == null) root else root + "/" + android.net.Uri.encode(action)
    var unavailable by remember(url) { mutableStateOf(false) }
    TextButton(onClick = { unavailable = runCatching { handler.openUri(url) }.isFailure }) {
        Text(url)
    }
    if (unavailable) SocialError(TimelineFailure.Unexpected)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModerationScreen(
    context: ReaderContext,
    up: (() -> Unit)?,
    openPost: (String) -> Unit,
    model: ModerationViewModel = hiltViewModel(),
) = key(context.key) {
    var page by remember { mutableStateOf(ModerationPage(emptyList(), null)) }
    var error by remember { mutableStateOf<TimelineFailure?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refusal by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ModerationDecision?>(null) }
    val scope = rememberCoroutineScope()
    fun load(cursor: String?) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                val next = model.service.history(context, cursor)
                page = if (cursor == null) next else next.copy(items = (page.items + next.items).distinctBy { it.id })
            } catch (e: Exception) {
                error = e.failure()
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(context) { load(null) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.moderation_history)) },
            navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            actions = {
                TextButton(enabled = !loading, onClick = {
                    load(null)
                }) { Text(stringResource(R.string.moderation_refresh)) }
            },
        )
    }) { padding ->
        LazyColumn(
            Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                TextButton(onClick = { refusal = true }) { Text(stringResource(R.string.moderation_refusal)) }
            }
            items(page.items, key = { it.id }) { action ->
                Column {
                    Text(action.kind, style = MaterialTheme.typography.titleMedium)
                    Text(action.reason)
                    Text(action.state + " · " + formatted(action.issued))
                    if (action.lifted != null) {
                        action.lifted?.let { Text(stringResource(R.string.moderation_lifted, formatted(it))) }
                    } else {
                        action.expires?.let { Text(stringResource(R.string.moderation_expires, formatted(it))) }
                    }
                    action.posts.forEach { id ->
                        TextButton(onClick = { openPost(id) }) { Text(stringResource(R.string.moderation_post, id)) }
                    }
                    action.appeal?.let { AppealSummary(it) }
                    if (action.canAppeal()) {
                        action.deadline?.let { Text(stringResource(R.string.moderation_deadline, formatted(it))) }
                        Button(onClick = { selected = action }) { Text(stringResource(R.string.moderation_appeal)) }
                    }
                }
            }
            item {
                SocialError(error)
                AccountStatusLink(context, error)
                if (loading) {
                    CircularProgressIndicator()
                } else if (page.cursor != null) {
                    TextButton(onClick = { load(page.cursor) }) { Text(stringResource(R.string.moderation_more)) }
                } else if (page.items.isEmpty() && error == null) {
                    Text(stringResource(R.string.moderation_empty))
                }
            }
        }
    }
    if (refusal || selected != null) {
        AppealDialog(context, model.service, selected, { updated ->
            page = page.copy(items = page.items.map { if (it.id == updated.id) updated else it })
        }) {
            selected = null
            refusal = false
        }
    }
}

@Composable
private fun AppealSummary(result: AppealResult) {
    Text(stringResource(R.string.moderation_result, result.state), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.moderation_submitted, formatted(result.submitted)))
    result.text?.let { Text(it) }
    result.decided?.let { Text(stringResource(R.string.moderation_decided, formatted(it))) }
    result.reason?.let { Text(it) }
}

@Composable
private fun AppealDialog(
    context: ReaderContext,
    service: Moderation,
    action: ModerationDecision?,
    update: (ModerationDecision) -> Unit,
    close: () -> Unit,
) {
    var decision by remember { mutableStateOf("") }
    var post by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    val token = remember(decision, post, comment) { UUID.randomUUID().toString() }
    val id = decision.trim()
    val validId = runCatching { UUID.fromString(id).toString().equals(id, ignoreCase = true) }.getOrDefault(false)
    var working by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var result by remember(decision) { mutableStateOf<AppealResult?>(null) }
    var error by remember(decision) { mutableStateOf<TimelineFailure?>(null) }
    val scope = rememberCoroutineScope()
    val valid = '\u0000' !in comment && comment.codePointCount(0, comment.length) <= 2000 && if (action == null) {
        validId && post.isNotBlank() && '\u0000' !in post && post.codePointCount(0, post.length) <= 100_000
    } else {
        action.canAppeal() && comment.isNotBlank()
    }
    fun submit(check: Boolean) {
        if (working || (!check && !valid)) return
        working = true
        error = null
        scope.launch {
            try {
                if (action != null) {
                    update(service.appeal(context, action.id, comment, token))
                    close()
                } else {
                    result =
                        if (check) {
                            service.current(
                                context,
                                id,
                            )
                        } else {
                            service.appealRefusal(context, id, post, comment, token)
                        }
                }
            } catch (e: Exception) {
                error = e.failure()
            } finally {
                working = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!working) close() },
        title = { Text(action?.kind ?: stringResource(R.string.moderation_refusal)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (action == null) {
                    Text(stringResource(R.string.moderation_enter_id))
                    OutlinedTextField(
                        decision,
                        { decision = it },
                        enabled = !working,
                        singleLine = true,
                        label = { Text(stringResource(R.string.moderation_decision)) },
                    )
                    TextButton(enabled = validId && !working, onClick = { submit(true) }) {
                        Text(stringResource(R.string.moderation_check))
                    }
                } else {
                    Text(action.reason)
                }
                if (result == null) {
                    if (action == null) {
                        OutlinedTextField(
                            post,
                            { post = it },
                            enabled = !working,
                            minLines = 3,
                            maxLines = 8,
                            label = { Text(stringResource(R.string.moderation_content)) },
                        )
                    }
                    val label = if (action == null) R.string.moderation_comment else R.string.moderation_reason
                    OutlinedTextField(
                        comment,
                        { comment = it },
                        enabled = !working,
                        minLines = 3,
                        maxLines = 8,
                        label = { Text(stringResource(label)) },
                        supportingText = { Text("${comment.codePointCount(0, comment.length)} / 2,000") },
                    )
                    Text(stringResource(R.string.moderation_once))
                }
                result?.let {
                    AppealSummary(it)
                    if (it.state == "overturned") Text(stringResource(R.string.moderation_overturned))
                }
                if (working) CircularProgressIndicator()
                if (action == null && error == TimelineFailure.NotOffered) {
                    Text(stringResource(R.string.moderation_not_found))
                } else {
                    SocialError(error)
                    if (action != null) AccountStatusLink(context, error, action.id)
                }
            }
        },
        confirmButton = {
            if (result == null) {
                Button(enabled = !working && valid, onClick = { confirming = true }) {
                    Text(stringResource(R.string.moderation_submit))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !working, onClick = close) { Text(stringResource(R.string.moderation_close)) }
        },
    )
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.moderation_confirm)) },
            confirmButton = {
                Button(onClick = {
                    confirming = false
                    submit(false)
                }) { Text(stringResource(R.string.moderation_submit)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

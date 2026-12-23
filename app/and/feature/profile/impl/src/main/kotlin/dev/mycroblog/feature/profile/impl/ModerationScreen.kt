package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.model.AppealResult
import dev.mycroblog.core.model.ModerationDecision
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RefusalDraft
import dev.mycroblog.core.model.TimelineFailure
import java.util.UUID

/** The page of the server that tells of the state of the account, also to one that this app cannot reach any more. */
private fun accountStatus(context: ReaderContext, decision: String? = null): String {
    val root = context.origin.trimEnd('/') + "/settings/account/status"
    return if (decision == null) root else root + "/" + android.net.Uri.encode(decision)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModerationScreen(
    context: ReaderContext,
    up: (() -> Unit)?,
    openPost: (String) -> Unit,
    model: ModerationViewModel = hiltViewModel(),
) {
    LaunchedEffect(context) { model.open(context) }
    var refusal by rememberSaveable(context.key) { mutableStateOf(false) }
    var selected by rememberSaveable(context.key) { mutableStateOf<String?>(null) }
    val page = model.page
    val failure = model.failure
    val browser = LocalUriHandler.current
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.moderation_history)) },
            navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            actions = {
                IconButton(onClick = { browser.openUri(accountStatus(context)) }) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, stringResource(R.string.moderation_browser))
                }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when {
                page != null -> {
                    if (failure != null) FailureBanner(failure, { model.refresh(context, pulled = false) })
                    Decisions(context, model, openPost, { refusal = true }) { selected = it }
                }

                failure != null -> FailureState(failure, { model.refresh(context, pulled = false) })

                else -> LoadingState()
            }
        }
    }
    val decision = page?.items?.find { it.id == selected }
    if (decision != null) {
        AppealForm(context, decision, model) {
            model.closeAppeal()
            selected = null
        }
    }
    val draft = model.refusal
    if (refusal && draft != null) {
        RefusalForm(context, draft, model) {
            model.closeRefusal(context)
            refusal = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Decisions(
    context: ReaderContext,
    model: ModerationViewModel,
    openPost: (String) -> Unit,
    openRefusal: () -> Unit,
    openAppeal: (String) -> Unit,
) {
    val page = model.page ?: return
    val list = rememberLazyListState()
    LoadOlderAtEnd(
        list,
        page.cursor != null && !model.loading && !model.loadingOlder && model.olderFailure == null,
    ) { model.loadOlder(context) }
    PullToRefreshBox(model.refreshing, { model.refresh(context) }, Modifier.fillMaxSize()) {
        ReadingList(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "refusal") {
                Card(Modifier.fillMaxWidth()) {
                    Lines {
                        Text(stringResource(R.string.moderation_refusal), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.moderation_refusal_help))
                        OutlinedButton(onClick = openRefusal) { Text(stringResource(R.string.moderation_appeal)) }
                    }
                }
            }
            if (page.items.isEmpty() && page.cursor == null) {
                item(key = "empty") {
                    Box(Modifier.fillParentMaxHeight(EMPTY_HEIGHT).fillMaxWidth()) {
                        StateMessage(
                            stringResource(R.string.moderation_empty),
                            icon = Icons.Outlined.VerifiedUser,
                        )
                    }
                }
            }
            items(page.items, key = { it.id }) { Decision(it, openPost) { openAppeal(it.id) } }
            pageFooter(model.loadingOlder, model.olderFailure) { model.loadOlder(context) }
        }
    }
}

private const val EMPTY_HEIGHT = 0.6f

@Composable
private fun Lines(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun Decision(action: ModerationDecision, openPost: (String) -> Unit, appeal: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Lines {
            Text(action.kind, style = MaterialTheme.typography.titleMedium)
            if (action.reason.isNotBlank()) Text(action.reason)
            val state = when (action.state) {
                "active" -> R.string.moderation_active
                "expired" -> R.string.moderation_expired
                "lifted" -> R.string.moderation_state_lifted
                else -> null
            }
            Secondary(
                listOfNotNull(state?.let { stringResource(it) }, readerDate(action.issued)).joinToString(" · "),
            )
            val lifted = action.lifted
            if (lifted != null) {
                Secondary(stringResource(R.string.moderation_lifted, readerDate(lifted)))
            } else {
                action.expires?.let { Secondary(stringResource(R.string.moderation_expires, readerDate(it))) }
            }
            if (action.posts.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    action.posts.forEachIndexed { index, id ->
                        TextButton(onClick = { openPost(id) }) {
                            Text(stringResource(R.string.moderation_post, index + 1))
                        }
                    }
                }
            }
            action.appeal?.let { AppealSummary(it) }
            if (action.canAppeal()) {
                action.deadline?.let { Text(stringResource(R.string.moderation_deadline, readerDate(it))) }
                Button(onClick = appeal) { Text(stringResource(R.string.moderation_appeal)) }
            }
        }
    }
}

@Composable
private fun Secondary(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

@Composable
private fun AppealSummary(result: AppealResult) {
    val state = when (result.state) {
        "upheld" -> R.string.moderation_upheld
        "overturned" -> R.string.moderation_withdrawn
        else -> R.string.moderation_pending
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.moderation_result, stringResource(state)),
            style = MaterialTheme.typography.titleSmall,
        )
        result.text?.let { Text(it) }
        Secondary(stringResource(R.string.moderation_submitted, readerDate(result.submitted)))
        result.decided?.let { Secondary(stringResource(R.string.moderation_decided, readerDate(it))) }
        result.reason?.let { Text(it) }
    }
}

@Composable
private fun AppealForm(
    context: ReaderContext,
    decision: ModerationDecision,
    model: ModerationViewModel,
    close: () -> Unit,
) {
    var reason by rememberSaveable { mutableStateOf("") }
    var confirming by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model.appealed) { if (model.appealed == decision.id) close() }
    FormDialog(close) {
        FormScreen(
            title = stringResource(R.string.moderation_appeal),
            confirm = stringResource(R.string.moderation_send),
            changed = reason.isNotBlank(),
            canConfirm = decision.canAppeal() && reason.isNotBlank() && reason.fits(COMMENT_MAX),
            onConfirm = { confirming = true },
            onClose = close,
            sending = model.working,
            failure = model.appealFailure,
        ) {
            Text(decision.kind, style = MaterialTheme.typography.titleMedium)
            if (decision.reason.isNotBlank()) Text(decision.reason)
            LongField(reason, { reason = it }, R.string.moderation_reason, COMMENT_MAX, !model.working)
            Text(stringResource(R.string.moderation_once))
            if (model.appealFailure != null) StatusLink(accountStatus(context, decision.id))
        }
    }
    ConfirmAppeal(confirming, { confirming = false }) { model.appeal(context, decision, reason) }
}

@Composable
private fun RefusalForm(context: ReaderContext, draft: RefusalDraft, model: ModerationViewModel, close: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val id = draft.decision.trim()
    val known = runCatching { UUID.fromString(id).toString().equals(id, ignoreCase = true) }.getOrDefault(false)
    val result = model.refusalResult
    val missing = model.appealFailure == TimelineFailure.NotOffered
    val enabled = !model.working
    fun edit(change: RefusalDraft) = model.edit(context, change)
    FormDialog(close) {
        FormScreen(
            title = stringResource(R.string.moderation_refusal),
            confirm = stringResource(R.string.moderation_send),
            changed = result == null && (draft.post.isNotBlank() || draft.comment.isNotBlank()),
            canConfirm = result == null && known && draft.post.isNotBlank() && draft.post.fits(POST_MAX) &&
                draft.comment.fits(COMMENT_MAX),
            onConfirm = { confirming = true },
            onClose = close,
            sending = model.working,
            failure = model.appealFailure.takeUnless { missing },
        ) {
            Text(stringResource(R.string.moderation_enter_id))
            OutlinedTextField(
                draft.decision,
                { edit(draft.copy(decision = it)) },
                Modifier.fillMaxWidth(),
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.moderation_decision)) },
                isError = id.isNotEmpty() && !known,
                supportingText = if (id.isEmpty() || known) {
                    null
                } else {
                    { Text(stringResource(R.string.moderation_bad_id)) }
                },
            )
            OutlinedButton(onClick = { model.check(context) }, enabled = enabled && known) {
                Text(stringResource(R.string.moderation_check))
            }
            if (missing) Text(stringResource(R.string.moderation_not_found))
            if (result != null) {
                AppealSummary(result)
                if (result.state == "overturned") Text(stringResource(R.string.moderation_overturned))
                return@FormScreen
            }
            LongField(
                draft.post,
                { edit(draft.copy(post = it)) },
                R.string.moderation_content,
                POST_MAX,
                enabled,
            )
            LongField(
                draft.comment,
                { edit(draft.copy(comment = it)) },
                R.string.moderation_comment,
                COMMENT_MAX,
                enabled,
            )
            Text(stringResource(R.string.moderation_once))
        }
    }
    ConfirmAppeal(confirming, { confirming = false }) { model.sendRefusal(context) }
}

@Composable
private fun LongField(value: String, change: (String) -> Unit, label: Int, limit: Int, enabled: Boolean) {
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        enabled = enabled,
        minLines = 4,
        label = { Text(stringResource(label)) },
        isError = !value.fits(limit),
        supportingText = {
            Text(stringResource(R.string.profile_count, value.codePointCount(0, value.length), limit))
        },
    )
}

private fun String.fits(limit: Int) = '\u0000' !in this && codePointCount(0, length) <= limit

@Composable
private fun StatusLink(url: String) {
    val browser = LocalUriHandler.current
    TextButton(onClick = { browser.openUri(url) }) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.padding(end = 8.dp))
        Text(stringResource(R.string.moderation_browser))
    }
}

@Composable
private fun ConfirmAppeal(open: Boolean, close: () -> Unit, send: () -> Unit) {
    if (!open) return
    ConfirmDialog(
        title = stringResource(R.string.moderation_confirm),
        message = stringResource(R.string.moderation_once),
        confirm = stringResource(R.string.moderation_submit),
        onConfirm = {
            close()
            send()
        },
        onDismiss = close,
    )
}

private const val COMMENT_MAX = 2_000
private const val POST_MAX = 100_000

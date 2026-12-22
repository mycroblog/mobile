package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.ModerationFailure
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportDraft
import dev.mycroblog.core.model.ReportReason
import dev.mycroblog.core.model.ReportRule
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.Reports
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePost
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The requests of the one report that is open. The form keeps what the reader entered. */
@HiltViewModel
internal class ReportModel @Inject constructor(private val service: Reports, private val writes: Writes) : ViewModel() {
    var rules by mutableStateOf<List<ReportRule>?>(null)
        private set
    var rulesFailed by mutableStateOf(false)
        private set
    var posts by mutableStateOf(emptyList<TimelinePost>())
        private set
    var morePosts by mutableStateOf(false)
        private set
    var postsLoading by mutableStateOf(false)
        private set
    var postsFailed by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var sent by mutableStateOf<String?>(null)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set

    private var opened: Pair<ReaderContext, String>? = null
    private var next: String? = null
    private var pages: Job? = null

    fun open(context: ReaderContext, target: ReportTarget) {
        if (opened == context to target.accountId) return
        opened = context to target.accountId
        pages?.cancel()
        posts = emptyList()
        next = null
        failure = null
        loadRules(context)
        if (target is ReportTarget.Person) loadPosts(context, target.accountId)
    }

    fun close() {
        opened = null
        sent = null
        failure = null
    }

    fun loadRules(context: ReaderContext) = attempt({ rulesFailed = it }) { rules = service.rules(context) }

    fun loadPosts(context: ReaderContext, account: String) {
        postsLoading = true
        pages = attempt({ postsFailed = it }, { postsLoading = false }) {
            val page = service.posts(context, account, next)
            posts = (posts + page.posts).distinctBy { it.post.id }
            next = page.next
            morePosts = next != null
        }
    }

    fun send(context: ReaderContext, draft: ReportDraft, token: String) {
        sending = true
        failure = null
        writes.send(context, draft.target, token, {
            try {
                service.submit(context, draft, token)
                TimelineLoad.Loaded
            } catch (e: ModerationFailure) {
                TimelineLoad.Failed(e.failure)
            }
        }) { result ->
            sending = false
            when {
                result == null -> sent = token
                opened != null -> failure = result
                else -> writes.tell(context, draft.target, result) { send(context, draft, token) }
            }
        }
    }

    override fun onCleared() {
        opened = null
    }

    private fun attempt(failed: (Boolean) -> Unit, done: () -> Unit = {}, block: suspend () -> Unit): Job {
        failed(false)
        return viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed(true)
            }
            done()
        }
    }
}

/** Reports [target] in a form; nothing for the reader's own things. */
@Composable
fun reportAction(context: ReaderContext, target: ReportTarget): List<MenuAction> {
    if (context.accountId == null || context.accountId == target.accountId) return emptyList()
    val dialogs = rowDialogs()
    return listOf(
        MenuAction(stringResource(target.label), Icons.Outlined.Flag, destructive = true) {
            dialogs.open(ReportForm, Reporting(context, target.excerpt()))
        },
    )
}

private val ReportTarget.label: Int
    get() = when (this) {
        is ReportTarget.Event -> R.string.report_event
        is ReportTarget.Voice -> R.string.report_voice
        is ReportTarget.Person -> if (post == null) R.string.report_account else R.string.report_post
    }

/** The state of a screen has no room for an article, and the form shows only the start of a post. */
private fun ReportTarget.excerpt(): ReportTarget = when (this) {
    is ReportTarget.Person -> copy(
        evidence = post?.let {
            val record = it.post
            it.copy(post = record.copy(article = record.article?.copy(body = emptyList()), quote = null, card = null))
        },
    )

    is ReportTarget.Event, is ReportTarget.Voice -> this
}

@Composable
internal fun ReportForm(context: ReaderContext, target: ReportTarget, close: () -> Unit) {
    val model = hiltViewModel<ReportModel>()
    val blank = ReportDraft(target)
    var reason by rememberSaveable { mutableStateOf(blank.reason) }
    var posts by rememberSaveable { mutableStateOf(blank.posts.toList()) }
    var rules by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var comment by rememberSaveable { mutableStateOf("") }
    var forward by rememberSaveable { mutableStateOf(false) }
    // The same report sent again is the same to the server, whose answer may have been lost.
    var token by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    fun edit(change: () -> Unit) {
        change()
        token = UUID.randomUUID().toString()
    }
    val draft = ReportDraft(target, reason, posts.toSet(), rules.toSet(), comment, forward)
    val finish = {
        model.close()
        close()
    }
    LaunchedEffect(context, target.accountId) { model.open(context, target) }
    if (model.sent == token) {
        AlertDialog(
            onDismissRequest = finish,
            title = { Text(stringResource(R.string.report_success)) },
            text = { Text(stringResource(R.string.report_privacy)) },
            confirmButton = { TextButton(onClick = finish) { Text(stringResource(android.R.string.ok)) } },
        )
        return
    }
    val enabled = !model.sending
    FormDialog(finish) {
        FormScreen(
            title = stringResource(target.label),
            confirm = stringResource(R.string.report_submit),
            changed = draft != blank,
            canConfirm = draft.valid(),
            onConfirm = { model.send(context, draft, token) },
            onClose = finish,
            sending = model.sending,
            failure = model.failure,
        ) {
            Text(target.title, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.report_privacy), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Reasons(reason, model.rules, enabled) {
                edit {
                    reason = it
                    rules = emptyList()
                }
            }
            if (reason == ReportReason.VIOLATION) {
                Column {
                    for (rule in model.rules.orEmpty()) {
                        CheckRow(rule.id in rules, enabled, { edit { rules = rules.toggle(rule.id, it) } }) {
                            Text(rule.text)
                            rule.hint?.takeIf { it.isNotBlank() }?.let { Secondary(it) }
                        }
                    }
                }
            }
            if (model.rulesFailed) {
                TextButton(onClick = { model.loadRules(context) }) { Text(stringResource(R.string.report_reload)) }
            }
            if (target is ReportTarget.Person) {
                Evidence(context, target, model, posts, enabled) { id, chosen ->
                    edit { posts = posts.toggle(id, chosen) }
                }
                target.remote?.let { domain ->
                    CheckRow(forward, enabled, { edit { forward = it } }) {
                        Text(stringResource(R.string.report_forward, domain))
                    }
                }
            }
            val length = comment.codePointCount(0, comment.length)
            OutlinedTextField(
                value = comment,
                onValueChange = { edit { comment = it } },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.report_comment)) },
                enabled = enabled,
                minLines = 3,
                isError = length > COMMENT_MAX,
                supportingText = { Text(stringResource(R.string.social_length, length, COMMENT_MAX)) },
            )
        }
    }
}

@Composable
private fun Reasons(chosen: ReportReason, rules: List<ReportRule>?, enabled: Boolean, choose: (ReportReason) -> Unit) {
    Column(Modifier.selectableGroup()) {
        for (reason in ReportReason.entries) {
            if (reason == ReportReason.VIOLATION && rules.isNullOrEmpty()) continue
            RadioRow(stringResource(reason.label), chosen == reason, enabled = enabled) { choose(reason) }
        }
    }
}

private val ReportReason.label: Int
    get() = when (this) {
        ReportReason.SPAM -> R.string.report_spam
        ReportReason.LEGAL -> R.string.report_legal
        ReportReason.VIOLATION -> R.string.report_violation
        ReportReason.OTHER -> R.string.report_other
    }

/** The reason of a report as the server names it. */
@Composable
fun reportCategory(value: String): String =
    stringResource((ReportReason.entries.find { it.name.equals(value, ignoreCase = true) } ?: ReportReason.OTHER).label)

@Composable
private fun Evidence(
    context: ReaderContext,
    person: ReportTarget.Person,
    model: ReportModel,
    chosen: List<String>,
    enabled: Boolean,
    choose: (String, Boolean) -> Unit,
) {
    val posts = (listOfNotNull(person.post) + model.posts).distinctBy { it.post.id }
    Column {
        if (posts.isNotEmpty() || model.postsLoading || model.postsFailed) {
            SectionHeader(stringResource(R.string.report_include), Modifier.padding(start = 0.dp))
        }
        for (post in posts) {
            val id = post.post.id
            CheckRow(id in chosen, enabled && (id in chosen || chosen.size < POSTS_MAX), { choose(id, it) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        PostPreview(post, maxLines = 2)
                        Secondary(readerDate(post.createdAt))
                    }
                    post.media.firstNotNullOfOrNull { it.still ?: it.preview }?.takeUnless { post.mediaHidden }?.let {
                        MotionImage(
                            it,
                            null,
                            Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }
        if (model.postsFailed) Text(stringResource(R.string.report_load_error))
        when {
            model.postsLoading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))

            model.morePosts || model.postsFailed -> TextButton(
                enabled = enabled,
                onClick = { model.loadPosts(context, person.accountId) },
            ) { Text(stringResource(if (model.postsFailed) R.string.social_retry else R.string.report_more)) }
        }
    }
}

@Composable
private fun Secondary(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** One choice of a group that allows several. */
@Composable
fun CheckRow(
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, null, enabled = enabled)
        Column(Modifier.weight(1f), content = content)
    }
}

private fun List<String>.toggle(id: String, on: Boolean) = if (on) this + id else this - id

private const val COMMENT_MAX = 1000
private const val POSTS_MAX = 20

package dev.mycroblog.feature.timeline.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.model.Article
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.DraftPolicy
import dev.mycroblog.core.model.DraftRule
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility
import java.net.URI

internal fun PostDraft.canSend(): Boolean {
    val poll = poll
    val article = article
    if (article != null) {
        return article.title.isNotBlank() && text.isNotBlank() && visibility != PostVisibility.DIRECT &&
            poll == null &&
            media.size <= 1
    }
    if (text.isBlank() && media.isEmpty()) return false
    if (poll == null) return true
    return media.isEmpty() && poll.options.size in 2..4 && poll.seconds in 300..2592000 &&
        poll.options.all {
            it.trim().length in 1..50
        } && poll.options.map { it.trim() }.distinct().size == poll.options.size
}

@Composable
private fun Input(label: Int, value: String, enabled: Boolean, update: (String) -> Unit) {
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = enabled, label = {
        Text(stringResource(label))
    }, singleLine = true)
}

@Composable
private fun Chip(label: Int, selected: Boolean, enabled: Boolean, update: (Boolean) -> Unit) {
    FilterChip(selected, { update(!selected) }, label = { Text(stringResource(label)) }, enabled = enabled)
}

@Composable
internal fun QuoteDraftPreview(view: ComposeViewModel, draft: PostDraft, enabled: Boolean) {
    if (draft.quotedStatusId == null) return
    val preview = view.quotePreview
    if (preview != null) {
        Text(stringResource(R.string.quote_context), style = MaterialTheme.typography.labelLarge)
        dev.mycroblog.core.designsystem.post.QuotePreview(preview)
        if (view.quoteApproval) Text(stringResource(R.string.quote_approval))
        if (draft.quoteRemote == true) Text(stringResource(R.string.quote_remote))
        if (!draft.validQuote) {
            Text(
                stringResource(R.string.quote_change_audience),
                color = MaterialTheme.colorScheme.error,
            )
        }
    } else {
        Text(stringResource(R.string.quote_missing))
        TextButton(enabled = enabled, onClick = view::retryQuote) { Text(stringResource(R.string.compose_retry)) }
    }
    TextButton(enabled = enabled, onClick = {
        view.edit(draft.copy(quotedStatusId = null, quoteVisibility = null, quoteRemote = null))
    }) { Text(stringResource(R.string.drafts_unquote)) }
}

@Composable
internal fun ExtraFields(view: ComposeViewModel, draft: PostDraft, enabled: Boolean) {
    val article = draft.article
    if (draft.quotedStatusId == null && view.mayWriteArticle && draft.poll == null &&
        draft.visibility != PostVisibility.DIRECT &&
        draft.spoilerText.isEmpty() && draft.media.isEmpty()
    ) {
        Chip(R.string.drafts_article, article != null, enabled) {
            view.edit(draft.copy(article = if (it) ArticleDraft() else null))
        }
    }
    if (article != null) {
        fun update(value: ArticleDraft) = view.edit(draft.copy(article = value))
        Input(R.string.drafts_title, article.title, enabled) { update(article.copy(title = it)) }
        Input(R.string.drafts_summary, article.summary, enabled) { update(article.copy(summary = it)) }
        Input(R.string.drafts_tags, article.tags, enabled) { update(article.copy(tags = it)) }
        Text(stringResource(R.string.drafts_markdown))
    }
}

@Composable
internal fun DraftControls(view: ComposeViewModel, draft: PostDraft, enabled: Boolean, onDrafts: (() -> Unit)?) {
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { view.insertImage(it.toString()) }
        }
    if (draft.article != null) {
        FlowRow {
            TextButton(enabled = enabled, onClick = {
                picker.launch(arrayOf("image/*"))
            }) { Text(stringResource(R.string.drafts_image)) }
            TextButton(enabled = enabled && draft.text.isNotBlank(), onClick = view::previewArticle) {
                Text(stringResource(R.string.drafts_preview))
            }
        }
        view.preview?.let {
            Text(it.summary)
            Text(stringResource(R.string.drafts_limits, it.bytes, it.maxBytes, it.images, it.maxImages))
            RenderArticle(it.html)
        }
    } else if (draft.media.isEmpty()) {
        val poll = draft.poll
        Chip(R.string.drafts_poll, poll != null, enabled) {
            view.edit(draft.copy(poll = if (it) EventPoll(listOf("", ""), 86400, false, false) else null))
        }
        if (poll != null) PollFields(poll, enabled) { view.edit(draft.copy(poll = it)) }
    }
    if (view.editingArticle) return
    Policy(draft.policy, enabled) { view.edit(draft.copy(policy = it)) }
    if (view.conflict) {
        Text(stringResource(R.string.drafts_conflict), color = MaterialTheme.colorScheme.error)
        TextButton(enabled = enabled, onClick = view::reload) { Text(stringResource(R.string.drafts_reload)) }
        TextButton(enabled = enabled && draft.validQuote, onClick = {
            view.saveRemote(true)
        }) { Text(stringResource(R.string.drafts_copy)) }
    }
    if (!view.conflict) {
        Schedule(view, enabled && view.valid(draft))
        if (view.remote) {
            TextButton(enabled = enabled && view.valid(draft), onClick = {
                view.saveRemote(after = dev.mycroblog.core.model.DraftAction.Publish)
            }) { Text(stringResource(R.string.drafts_publish)) }
        }
    }
    if (!view.remote && !view.conflict) {
        FlowRow {
            TextButton(enabled = enabled && draft.validQuote, onClick = {
                view.saveRemote()
            }) { Text(stringResource(R.string.drafts_upload)) }
            if (onDrafts !=
                null
            ) {
                TextButton(enabled = enabled, onClick = onDrafts) { Text(stringResource(R.string.drafts_title_list)) }
            }
        }
    }
}

@Composable
private fun PollFields(poll: EventPoll, enabled: Boolean, update: (EventPoll) -> Unit) {
    poll.options.forEachIndexed { index, option ->
        Input(R.string.drafts_option, option, enabled) { value ->
            update(poll.copy(options = poll.options.toMutableList().apply { set(index, value) }))
        }
    }
    FlowRow {
        if (poll.options.size <
            4
        ) {
            TextButton(enabled = enabled, onClick = {
                update(poll.copy(options = poll.options + ""))
            }) { Text(stringResource(R.string.drafts_add)) }
        }
        if (poll.options.isNotEmpty()) {
            TextButton(enabled = enabled, onClick = {
                update(poll.copy(options = poll.options.dropLast(1)))
            }) { Text(stringResource(R.string.drafts_remove)) }
        }
    }
    Input(R.string.drafts_seconds, poll.seconds.takeIf { it > 0 }?.toString().orEmpty(), enabled) {
        update(
            poll.copy(
                seconds =
                    it.toIntOrNull() ?: 0,
            ),
        )
    }
    Chip(R.string.drafts_multiple, poll.multiple, enabled) { update(poll.copy(multiple = it)) }
    Chip(R.string.drafts_totals, poll.hideTotals, enabled) { update(poll.copy(hideTotals = it)) }
}

private val audiences = mapOf(
    "nobody" to R.string.drafts_self,
    "mentioned" to R.string.drafts_mentioned,
    "followers" to R.string.drafts_followers,
    "everyone" to R.string.drafts_everyone,
)

@Composable
private fun Policy(policy: DraftPolicy?, enabled: Boolean, update: (DraftPolicy?) -> Unit) {
    Chip(R.string.drafts_policy, policy != null, enabled) { update(if (it) DraftPolicy() else null) }
    if (policy == null) return
    Rule(R.string.drafts_replies, policy.reply, enabled) { update(policy.copy(reply = it)) }
    Rule(R.string.drafts_boosts, policy.boost, enabled) { update(policy.copy(boost = it)) }
    Rule(R.string.drafts_quotes, policy.quote, enabled) { update(policy.copy(quote = it)) }
}

@Composable
private fun Rule(label: Int, rule: DraftRule?, enabled: Boolean, update: (DraftRule?) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(R.string.drafts_default, rule == null, enabled) { update(null) }
        for ((name, value) in audiences) Chip(value, rule?.automatic == name, enabled) { update(DraftRule(name)) }
    }
    if (rule != null && rule.automatic != "everyone") {
        Text(stringResource(R.string.drafts_approval))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(R.string.drafts_none, rule.manual == null, enabled) { update(rule.copy(manual = null)) }
            val options = audiences.keys.toList()
            for (name in options.drop(options.indexOf(rule.automatic) + 1)) {
                Chip(audiences.getValue(name), rule.manual == name, enabled) { update(rule.copy(manual = name)) }
            }
        }
    }
}

@Composable
internal fun ArticleBody(id: String, article: Article, sensitive: Boolean, own: Boolean, edit: () -> Unit) {
    // List refreshes and interaction responses carry only the article summary.
    var body by remember(id, article.title, article.summary) { mutableStateOf(article.body) }
    LaunchedEffect(article.body) { if (article.body.isNotEmpty()) body = article.body }
    var opened by rememberSaveable(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        if (sensitive && !opened) {
            TextButton(onClick = { opened = true }) { Text(stringResource(R.string.drafts_show)) }
        } else {
            RenderArticle(body)
            if (sensitive) TextButton(onClick = { opened = false }) { Text(stringResource(R.string.drafts_hide)) }
        }
        if (own) TextButton(onClick = edit) { Text(stringResource(R.string.drafts_edit_article)) }
    }
}

private val imageTag = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
private val source = Regex("""\bsrc="([^"]+)"""")
private val alt = Regex("""\balt="([^"]*)"""")

private fun web(url: String) = runCatching {
    URI(url).scheme?.lowercase() in listOf("https", "http")
}.getOrDefault(false)

@Composable
private fun RenderArticle(html: String) {
    val handler = LocalUriHandler.current
    val listener = remember(handler) {
        LinkInteractionListener { link ->
            val address = (link as? LinkAnnotation.Url)?.url
            if (address != null && web(address)) runCatching { handler.openUri(address) }
        }
    }
    var position = 0
    for (match in imageTag.findAll(html)) {
        if (match.range.first > position) ArticleText(html.substring(position, match.range.first), listener)
        val url = source.find(match.value)?.groupValues?.get(1)
        val description = alt.find(match.value)?.groupValues?.get(1)
        if (url != null && web(url)) MotionImage(url, description, Modifier.fillMaxWidth())
        position = match.range.last + 1
    }
    if (position < html.length) ArticleText(html.substring(position), listener)
}

@Composable
private fun ArticleText(html: String, listener: LinkInteractionListener) {
    val value = remember(html, listener) { AnnotatedString.fromHtml(html, linkInteractionListener = listener) }
    Text(value, style = MaterialTheme.typography.bodyLarge)
}

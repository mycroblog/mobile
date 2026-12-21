package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostAudience
import dev.mycroblog.core.model.PostDetail
import dev.mycroblog.core.model.PostDetailEntry
import dev.mycroblog.core.model.PostDetailPage
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostRule
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException

@Composable
internal fun PostMoreActions(
    context: ReaderContext,
    post: PostRecord,
    own: Boolean,
    visible: Boolean,
    canReact: Boolean,
    model: SocialViewModel,
    profile: (String) -> Unit,
    open: (String) -> Unit,
    quote: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var detail by rememberSaveable(context.key, post.id) { mutableStateOf<PostDetail?>(null) }
    var policy by rememberSaveable(context.key, post.id) { mutableStateOf(false) }
    var reacting by rememberSaveable(context.key, post.id) { mutableStateOf(false) }

    fun act(kind: ActionKind, text: String = "") = model.act(context, SocialAction(kind, post.id, text))
    Box {
        TextButton(enabled = !model.writing, onClick = { expanded = true }) { Text(stringResource(R.string.post_more)) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            @Composable
            fun option(label: Int, enabled: Boolean = true, action: () -> Unit) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    enabled = enabled,
                    onClick = {
                        expanded = false
                        action()
                    },
                )
            }
            option(R.string.post_react, canReact) { reacting = true }
            option(R.string.post_reactions) { detail = PostDetail.REACTIONS }
            if (post.threadMuted) {
                option(R.string.post_unmute) { act(ActionKind.UNMUTE_THREAD) }
            } else {
                option(R.string.post_mute) { act(ActionKind.MUTE_THREAD) }
            }
            if (visible) {
                option(R.string.post_translate) { detail = PostDetail.TRANSLATION }
                option(R.string.post_history) { detail = PostDetail.HISTORY }
            }
            if (post.eventId == null) {
                if (own) {
                    if (post.rules.isNotEmpty()) option(R.string.post_policy) { policy = true }
                    if (post.pinned) {
                        option(R.string.post_unpin) { act(ActionKind.UNPIN) }
                    } else if (post.visibility != PostVisibility.DIRECT) {
                        option(R.string.post_pin) { act(ActionKind.PIN) }
                    }
                    option(R.string.post_quotes) { detail = PostDetail.QUOTES }
                }
                if (visible && post.canQuote(context.accountId)) {
                    option(R.string.post_quote) { quote(post.id) }
                }
                val quoted = post.quotedPostId
                if (visible && quoted != null && post.quote == null) {
                    val title = if (post.quoteState in listOf("muted_account", "blocked_domain")) {
                        stringResource(R.string.post_quoted_hidden, post.quoteState.orEmpty().replace('_', ' '))
                    } else {
                        stringResource(R.string.post_quoted)
                    }
                    DropdownMenuItem(text = { Text(title) }, onClick = {
                        expanded = false
                        open(quoted)
                    })
                }
            }
        }
    }
    if (policy) {
        PolicyDialog(post, { policy = false }) { kind, rule ->
            policy = false
            model.act(context, SocialAction(ActionKind.POLICY, post.id, kind, rule = rule))
        }
    }
    if (reacting) {
        var emoji by rememberSaveable { mutableStateOf(post.reaction.orEmpty()) }
        AlertDialog(
            onDismissRequest = { reacting = false },
            title = { Text(stringResource(R.string.post_react)) },
            text = {
                Column {
                    Text(stringResource(R.string.post_react_info))
                    EmojiPicker(context, true) { emoji = it }
                    OutlinedTextField(
                        value = emoji,
                        onValueChange = { emoji = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.post_emoji)) },
                    )
                    // The status includes only the twenty most common reactions.
                    TextButton(onClick = {
                        reacting = false
                        act(ActionKind.UNREACT)
                    }) { Text(stringResource(R.string.post_unreact)) }
                }
            },
            confirmButton = {
                Button(enabled = emoji.trim().length in 1..130, onClick = {
                    reacting = false
                    act(ActionKind.REACT, emoji.trim())
                }) { Text(stringResource(R.string.post_react)) }
            },
            dismissButton = {
                TextButton(onClick = { reacting = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    detail?.let { kind ->
        DetailSheet(context, model, post.id, kind, profile, open) { detail = null }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailSheet(
    context: ReaderContext,
    model: SocialViewModel,
    id: String,
    kind: PostDetail,
    profile: (String) -> Unit,
    open: (String) -> Unit,
    close: () -> Unit,
) {
    val title = when (kind) {
        PostDetail.REACTIONS -> R.string.post_reactions
        PostDetail.QUOTES -> R.string.post_quotes
        PostDetail.HISTORY -> R.string.post_history
        PostDetail.TRANSLATION -> R.string.post_translate
    }
    var language by rememberSaveable { mutableStateOf(Locale.getDefault().toLanguageTag()) }
    var request by remember(context, id, kind) {
        mutableStateOf(if (kind == PostDetail.TRANSLATION) null else PostDetailRequest(id, kind))
    }
    var page by remember { mutableStateOf(PostDetailPage()) }
    var loading by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        val query = request ?: return@LaunchedEffect
        loading = true
        val result = try {
            model.details(context, query)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PostDetailPage(failure = TimelineFailure.Unexpected)
        }
        page = when {
            result.failure != null -> page.copy(failure = result.failure)
            query.cursor != null -> result.copy(entries = page.entries + result.entries)
            else -> result
        }
        loaded = true
        loading = false
        request = null
    }
    LaunchedEffect(removing, model.writing) {
        val quote = removing ?: return@LaunchedEffect
        if (!model.writing) {
            if (model.writeFailure == null) page = page.copy(entries = page.entries.filter { it.postId != quote })
            removing = null
        }
    }
    ModalBottomSheet(onDismissRequest = close) {
        LazyColumn(modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 24.dp)) {
            item {
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
                if (kind == PostDetail.TRANSLATION) {
                    Text(stringResource(R.string.post_translate_info))
                    OutlinedTextField(
                        value = language,
                        onValueChange = { language = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.post_language)) },
                    )
                    Button(
                        enabled = !loading && language.trim().length in 1..35,
                        onClick = { request = PostDetailRequest(id, kind, language.trim()) },
                    ) { Text(stringResource(title)) }
                }
                if (kind == PostDetail.QUOTES) SocialError(model.writeFailure)
            }
            items(page.entries.size) { index ->
                val entry = page.entries[index]
                DetailEntry(entry, {
                    close()
                    entry.profileId?.let(profile)
                    entry.postId?.let(open)
                }, { pending = entry.postId })
            }
            item {
                SocialError(page.failure)
                if (loading) {
                    CircularProgressIndicator()
                } else if (loaded && page.entries.isEmpty() && page.nextCursor == null && page.failure == null) {
                    Text(stringResource(R.string.post_details_empty))
                }
                if ((page.nextCursor != null || page.failure != null) && kind != PostDetail.TRANSLATION) {
                    TextButton(
                        enabled = !loading,
                        onClick = { request = PostDetailRequest(id, kind, cursor = page.nextCursor) },
                    ) {
                        Text(
                            stringResource(
                                if (page.failure ==
                                    null
                                ) {
                                    R.string.post_details_more
                                } else {
                                    R.string.compose_retry
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
    pending?.let { quote ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.post_revoke_question)) },
            confirmButton = {
                TextButton(enabled = !model.writing, onClick = {
                    pending = null
                    removing = quote
                    model.act(context, SocialAction(ActionKind.REVOKE_QUOTE, id, quote))
                }) { Text(stringResource(R.string.post_revoke)) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun DetailEntry(entry: PostDetailEntry, open: () -> Unit, revoke: () -> Unit) {
    var revealed by remember(entry) { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 12.dp)) {
        if (entry.profileId != null || entry.postId != null) {
            TextButton(onClick = open) {
                entry.reaction?.let { dev.mycroblog.core.designsystem.post.ReactionGlyph(it) }
                Text(entry.title)
            }
        } else if (entry.title.isNotBlank()) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium)
        }
        entry.date?.let {
            Text(DateFormat.getDateTimeInstance().format(Date(it)), style = MaterialTheme.typography.labelMedium)
        }
        if (entry.warning.isNotBlank() && !revealed) {
            Text(entry.warning)
            TextButton(onClick = { revealed = true }) { Text(stringResource(R.string.post_details_show)) }
        } else if (entry.body.isNotEmpty()) {
            Text(entry.body)
        }
        if (entry.approved) TextButton(onClick = revoke) { Text(stringResource(R.string.post_revoke)) }
    }
}

@Composable
private fun PolicyDialog(post: PostRecord, close: () -> Unit, save: (String, PostRule) -> Unit) {
    val interaction = mapOf(
        "reply" to R.string.post_policy_reply,
        "announce" to R.string.post_policy_boost,
        "quote" to R.string.post_policy_quote,
    ).filterKeys { key ->
        key in post.rules &&
            (key == "reply" || post.visibility !in listOf(PostVisibility.DIRECT, PostVisibility.PRIVATE))
    }
    if (interaction.isEmpty()) return
    var kind by remember { mutableStateOf(interaction.keys.first()) }
    var rule by remember(kind) { mutableStateOf(post.rules.getValue(kind)) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.post_policy)) },
        text = {
            Column {
                Selector(interaction, kind) { kind = it }
                Text(stringResource(R.string.post_policy_automatic))
                Selector(PostAudience.entries.associateWith { it.label() }, rule.automatic) { automatic ->
                    val next = PostRule(automatic)
                    rule = next.copy(manual = rule.manual?.takeIf { it in next.wider })
                }
                if (rule.wider.isNotEmpty()) {
                    Text(stringResource(R.string.post_policy_manual))
                    val choices = mapOf<PostAudience?, Int>(null to R.string.post_policy_none) +
                        rule.wider.associateWith { it.label() }
                    Selector(choices, rule.manual) { rule = rule.copy(manual = it) }
                }
                Text(stringResource(R.string.post_policy_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = rule != post.rules[kind], onClick = { save(kind, rule) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private fun PostAudience.label() = when (this) {
    PostAudience.NOBODY -> R.string.post_policy_nobody
    PostAudience.MENTIONED -> R.string.post_policy_mentioned
    PostAudience.FOLLOWERS -> R.string.post_policy_followers
    PostAudience.EVERYONE -> R.string.post_policy_everyone
}

@Composable
private fun <T> Selector(choices: Map<T, Int>, value: T, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(stringResource(choices.getValue(value))) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                    expanded = false
                    onSelect(key)
                })
            }
        }
    }
}

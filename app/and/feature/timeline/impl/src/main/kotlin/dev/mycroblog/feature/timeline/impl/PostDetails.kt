package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.HandleText
import dev.mycroblog.core.designsystem.LanguageSheet
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.deviceLanguages
import dev.mycroblog.core.designsystem.languageName
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostAudience
import dev.mycroblog.core.model.PostDetail
import dev.mycroblog.core.model.PostDetailEntry
import dev.mycroblog.core.model.PostDetailPage
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostRule
import dev.mycroblog.core.model.PostTranslation
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.social.FormWrite
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.core.social.SocialViewModel
import kotlinx.coroutines.CancellationException

private val PostDetail.title: Int
    get() = when (this) {
        PostDetail.REACTIONS -> R.string.post_reactions
        PostDetail.QUOTES -> R.string.post_quotes
        PostDetail.HISTORY -> R.string.post_history
        PostDetail.TRANSLATION -> R.string.post_translate
    }

/** What is known about a post beside itself, read a page at a time when it is asked for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailSheet(
    context: ReaderContext,
    model: SocialViewModel,
    item: TimelinePost,
    kind: PostDetail,
    routes: PostRoutes,
    close: () -> Unit,
) {
    val id = item.post.id
    val locale = LocalConfiguration.current.locales[0]
    // A person who asks for a translation wants it in the language they read the app in.
    var language by rememberSaveable { mutableStateOf(locale.toLanguageTag()) }
    var request by remember(context, id, kind) {
        mutableStateOf<PostDetailRequest?>(PostDetailRequest(id, kind, language))
    }
    var page by remember { mutableStateOf(PostDetailPage()) }
    var pending by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val loading = request != null
    LaunchedEffect(request) {
        val query = request ?: return@LaunchedEffect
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
        request = null
    }
    val sending = removing?.let { model.sending(context, id to it) } == true
    LaunchedEffect(removing, sending) {
        val quote = removing ?: return@LaunchedEffect
        if (!sending && model.form(REVOKING) == FormWrite.Saved) {
            page = page.copy(entries = page.entries.filter { it.post?.id != quote })
            removing = null
        }
    }
    DisposableEffect(model) { onDispose { model.closed(REVOKING) } }
    fun load() {
        page = page.copy(failure = null)
        request = PostDetailRequest(id, kind, language, page.nextCursor)
    }
    val list = rememberLazyListState()
    LoadOlderAtEnd(list, page.nextCursor != null && !loading && page.failure == null, ::load)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth(), state = list) {
            item {
                Text(
                    stringResource(kind.title),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (kind == PostDetail.TRANSLATION) {
                    TranslationLanguage(language, enabled = !loading) {
                        language = it
                        page = PostDetailPage()
                        request = PostDetailRequest(id, kind, it)
                    }
                }
                if (kind == PostDetail.REACTIONS) ReactionFilter(page.entries, filter) { filter = it }
                if (kind == PostDetail.QUOTES) SocialError((model.form(REVOKING) as? FormWrite.Failed)?.failure)
            }
            val shown = page.entries.filter { filter == null || it.reaction?.name == filter }
            itemsIndexed(shown) { index, entry ->
                if (index > 0 && kind != PostDetail.REACTIONS) HorizontalDivider()
                DetailEntry(context, entry, {
                    close()
                    routes.profile(it)
                }, {
                    close()
                    routes.open(it)
                }, { pending = entry.post?.id })
            }
            if (!loading && shown.isEmpty() && page.nextCursor == null && page.failure == null) {
                item {
                    Text(
                        stringResource(R.string.post_details_empty),
                        Modifier.fillMaxWidth().padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            pageFooter(loading, page.failure, ::load)
        }
    }
    pending?.let { quote ->
        ConfirmDialog(
            title = stringResource(R.string.post_revoke_question),
            confirm = stringResource(R.string.post_revoke),
            destructive = true,
            onConfirm = {
                pending = null
                removing = quote
                model.act(context, SocialAction(ActionKind.REVOKE_QUOTE, id, quote), REVOKING)
            },
            onDismiss = { pending = null },
        )
    }
}

/** The form that takes a quote back tells of its failure over the screen. */
private const val REVOKING = "revoke"

/** The language a post is translated to. */
@Composable
private fun TranslationLanguage(language: String, enabled: Boolean, change: (String) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AssistChip(
            { choosing = true },
            enabled = enabled,
            label = { Text(stringResource(R.string.post_translate_to, languageName(language))) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) },
        )
        Text(
            stringResource(R.string.post_translate_info),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (choosing) LanguageSheet(language, listOf(language) + deviceLanguages(), change) { choosing = false }
}

/** Shows only those who reacted with one emoji. */
@Composable
private fun ReactionFilter(entries: List<PostDetailEntry>, selected: String?, select: (String?) -> Unit) {
    val reactions = remember(entries) { entries.mapNotNull { it.reaction }.distinctBy { it.name } }
    if (reactions.size < 2) return
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected == null, { select(null) }, label = { Text(stringResource(R.string.post_reactions_all)) })
        reactions.forEach { reaction ->
            FilterChip(
                selected == reaction.name,
                { select(reaction.name.takeIf { it != selected }) },
                label = { ReactionGlyph(reaction) },
            )
        }
    }
}

@Composable
private fun DetailEntry(
    context: ReaderContext,
    entry: PostDetailEntry,
    profile: (String) -> Unit,
    open: (String) -> Unit,
    revoke: () -> Unit,
) {
    val account = entry.account
    val post = entry.post
    when {
        account != null -> PersonRow(
            account,
            supporting = {
                Column {
                    account.handle?.let { HandleText(it) }
                    entry.date?.let { Text(readerDate(it), style = MaterialTheme.typography.bodySmall) }
                }
            },
            trailing = entry.reaction?.let { { ReactionGlyph(it) } },
            onClick = { profile(account.id) },
        )

        post != null -> Column {
            SocialPost(post, open, { id, _ -> open(id) }, context, showDivider = false, actions = false)
            if (entry.approved) {
                TextButton(revoke, Modifier.align(Alignment.End).padding(end = 8.dp)) {
                    Text(stringResource(R.string.post_revoke))
                }
            }
        }

        else -> Version(entry)
    }
}

/** Which languages a post was translated between. A post without a language names only the one it is read in. */
@Composable
internal fun translationLanguages(translation: PostTranslation): String {
    val source = languageName(translation.source, LocalConfiguration.current.locales[0])
    val target = languageName(translation.target)
    return if (source == null) {
        stringResource(R.string.post_translated_to, target)
    } else {
        stringResource(R.string.post_translated, source, target)
    }
}

/** An earlier version of the post, or its translation. */
@Composable
private fun Version(entry: PostDetailEntry) {
    var revealed by remember(entry) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        entry.translation?.let {
            val languages = translationLanguages(it)
            Text(listOfNotNull(languages, it.provider).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
        }
        entry.date?.let { Text(readerDate(it), style = MaterialTheme.typography.labelLarge) }
        if (entry.title.isNotBlank()) Text(entry.title, style = MaterialTheme.typography.titleMedium)
        if (entry.warning.isNotBlank()) Text(entry.warning)
        if (entry.warning.isNotBlank() && !revealed) {
            TextButton(onClick = { revealed = true }) { Text(stringResource(R.string.post_details_show)) }
        } else if (entry.body.isNotEmpty()) {
            Text(
                entry.body,
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            )
        }
    }
}

@Composable
internal fun PolicyDialog(post: PostRecord, close: () -> Unit, save: (String, PostRule) -> Unit) {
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
                Text(stringResource(R.string.drafts_save))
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

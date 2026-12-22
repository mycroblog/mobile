package dev.mycroblog.feature.timeline.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ChoiceDialog
import dev.mycroblog.core.designsystem.LanguageSheet
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.deviceLanguages
import dev.mycroblog.core.designsystem.languageName
import dev.mycroblog.core.model.ArticleDraft
import dev.mycroblog.core.model.DraftPolicy
import dev.mycroblog.core.model.DraftRule
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostVisibility

internal val PostVisibility.icon: ImageVector
    get() = when (this) {
        PostVisibility.PUBLIC -> Icons.Outlined.Public
        PostVisibility.LOCAL -> Icons.Outlined.Home
        PostVisibility.UNLISTED -> Icons.Outlined.VisibilityOff
        PostVisibility.PRIVATE -> Icons.Outlined.Group
        PostVisibility.DIRECT -> Icons.Outlined.AlternateEmail
    }

internal val PostVisibility.label: Int
    get() = when (this) {
        PostVisibility.PUBLIC -> R.string.compose_public
        PostVisibility.LOCAL -> R.string.compose_local
        PostVisibility.UNLISTED -> R.string.compose_unlisted
        PostVisibility.PRIVATE -> R.string.compose_private
        PostVisibility.DIRECT -> R.string.compose_direct
    }

private val PostVisibility.explanation: Int
    get() = when (this) {
        PostVisibility.PUBLIC -> R.string.audience_public
        PostVisibility.LOCAL -> R.string.audience_local
        PostVisibility.UNLISTED -> R.string.audience_unlisted
        PostVisibility.PRIVATE -> R.string.audience_private
        PostVisibility.DIRECT -> R.string.audience_direct
    }

@Composable
private fun sheetRow() = ListItemDefaults.colors(containerColor = Color.Transparent)

/** Who writes and who can read it. A tap explains the audiences and changes the current one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudienceButton(
    handle: String,
    current: PostVisibility,
    audiences: List<PostVisibility>,
    enabled: Boolean,
    select: (PostVisibility) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            handle,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val choice = audiences.any { it != current }
        AssistChip(
            onClick = { open = true },
            enabled = enabled && choice,
            label = { Text(stringResource(current.label)) },
            leadingIcon = { Icon(current.icon, stringResource(R.string.compose_audience), Modifier.size(18.dp)) },
            trailingIcon = { if (choice) Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp)) },
        )
    }
    if (!open) return
    ModalBottomSheet({ open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.compose_audience))
            audiences.forEach { audience ->
                ListItem(
                    modifier = Modifier.selectable(audience == current, role = Role.RadioButton) {
                        open = false
                        select(audience)
                    },
                    colors = sheetRow(),
                    leadingContent = { Icon(audience.icon, null) },
                    content = { Text(stringResource(audience.label)) },
                    supportingContent = { Text(stringResource(audience.explanation)) },
                    trailingContent = { RadioButton(audience == current, null) },
                )
            }
        }
    }
}

/** What is set once in a while, as rows that show their current value. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposerOptions(view: ComposeViewModel, draft: PostDraft, close: () -> Unit) {
    var language by rememberSaveable { mutableStateOf(false) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (view.mayWriteArticle) {
                SwitchRow(
                    Icons.AutoMirrored.Outlined.Article,
                    R.string.drafts_article,
                    draft.article != null,
                ) { view.edit(draft.copy(article = if (it) ArticleDraft() else null)) }
            }
            if (draft.media.isNotEmpty() || draft.article != null) {
                SwitchRow(
                    Icons.Outlined.Warning,
                    if (draft.article == null) R.string.compose_sensitive else R.string.compose_sensitive_article,
                    draft.sensitive,
                ) { view.edit(draft.copy(sensitive = it)) }
            }
            OptionRow(
                Icons.Outlined.Language,
                R.string.compose_language,
                view.language?.let { languageName(it) } ?: stringResource(R.string.compose_language_none),
            ) { language = true }
            if (!view.editing && !view.board) {
                if (!view.conflict && draft.scheduledAt == null) {
                    OptionRow(Icons.Outlined.Schedule, R.string.drafts_schedule, stringResource(R.string.compose_now)) {
                        schedule = true
                    }
                }
                Permissions(draft.policy) { view.edit(draft.copy(policy = it)) }
            }
        }
    }
    if (language) {
        val first = listOfNotNull(view.language, view.defaults.language) + deviceLanguages()
        LanguageSheet(view.language.orEmpty(), first, { view.edit(draft.copy(language = it)) }) { language = false }
    }
    if (schedule) {
        ScheduleDialog(view.defaults, null, {
            view.edit(draft.copy(scheduledAt = it))
            close()
        }) { schedule = false }
    }
}

@Composable
private fun OptionRow(icon: ImageVector?, label: Int, value: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        colors = sheetRow(),
        leadingContent = icon?.let { { Icon(it, null) } },
        content = { Text(stringResource(label)) },
        supportingContent = { Text(value) },
    )
}

@Composable
private fun SwitchRow(icon: ImageVector, label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = change),
        colors = sheetRow(),
        leadingContent = { Icon(icon, null) },
        content = { Text(stringResource(label)) },
        trailingContent = { Switch(checked, null) },
    )
}

private val people = mapOf(
    "nobody" to R.string.drafts_self,
    "mentioned" to R.string.drafts_mentioned,
    "followers" to R.string.drafts_followers,
    "everyone" to R.string.drafts_everyone,
)

@Composable
private fun Permissions(policy: DraftPolicy?, update: (DraftPolicy?) -> Unit) {
    val current = policy ?: DraftPolicy()

    // Without any rule of its own, a post follows the account.
    fun change(value: DraftPolicy) = update(value.takeUnless { it == DraftPolicy() })
    SectionHeader(stringResource(R.string.drafts_policy))
    Permission(Icons.AutoMirrored.Outlined.Reply, R.string.drafts_replies, current.reply) {
        change(current.copy(reply = it))
    }
    Permission(Icons.Outlined.Repeat, R.string.drafts_boosts, current.boost) { change(current.copy(boost = it)) }
    Permission(Icons.Outlined.FormatQuote, R.string.drafts_quotes, current.quote) { change(current.copy(quote = it)) }
}

/** Who may do something at once and, below them, who may after the author approves. */
@Composable
private fun Permission(icon: ImageVector, label: Int, rule: DraftRule?, update: (DraftRule?) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    var approving by rememberSaveable { mutableStateOf(false) }
    OptionRow(icon, label, stringResource(rule?.let { people[it.automatic] } ?: R.string.drafts_default)) {
        choosing = true
    }
    val wider = people.keys.drop(people.keys.indexOf(rule?.automatic) + 1)
    if (rule != null && wider.isNotEmpty()) {
        ListItem(
            modifier = Modifier.clickable { approving = true }.padding(start = 40.dp),
            colors = sheetRow(),
            content = { Text(stringResource(R.string.drafts_approval)) },
            supportingContent = { Text(stringResource(people[rule.manual] ?: R.string.drafts_none)) },
        )
    }
    if (choosing) {
        ChoiceDialog(
            stringResource(label),
            listOf(null) + people.keys,
            rule?.automatic,
            { stringResource(people[it] ?: R.string.drafts_default) },
            {
                choosing = false
                update(it?.let(::DraftRule))
            },
            { choosing = false },
        )
    }
    if (approving && rule != null) {
        ChoiceDialog(
            stringResource(R.string.drafts_approval),
            listOf(null) + wider,
            rule.manual,
            { stringResource(people[it] ?: R.string.drafts_none) },
            {
                approving = false
                update(rule.copy(manual = it))
            },
            { approving = false },
        )
    }
}

@Composable
internal fun ArticleFields(article: ArticleDraft, enabled: Boolean, update: (ArticleDraft) -> Unit) {
    OutlinedTextField(
        article.title,
        { update(article.copy(title = it.replace('\n', ' '))) },
        Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(R.string.drafts_title)) },
        supportingText = { Text(stringResource(R.string.compose_counter, article.title.points, TITLE_LIMIT)) },
        isError = article.title.points > TITLE_LIMIT,
        textStyle = MaterialTheme.typography.titleLarge,
    )
    OutlinedTextField(
        article.summary,
        { update(article.copy(summary = it)) },
        Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(R.string.drafts_summary)) },
        supportingText = { Text(stringResource(R.string.compose_counter, article.summary.points, SUMMARY_LIMIT)) },
        isError = article.summary.points > SUMMARY_LIMIT,
    )
    OutlinedTextField(
        article.tags,
        { update(article.copy(tags = it)) },
        Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(R.string.drafts_tags)) },
        supportingText = {
            if (article.validTags) {
                Text(stringResource(R.string.compose_counter, article.hashtags.size, TAG_LIMIT))
            } else {
                Text(stringResource(R.string.compose_problem_tags))
            }
        },
        isError = !article.validTags,
        singleLine = true,
    )
}

/** How long a poll can stay open, in seconds. */
private val durations = listOf(300, 3600, 86400, 604800, 2592000)

/** The length of a poll in words. A draft from elsewhere can hold one that the menu does not offer. */
@Composable
internal fun pollDuration(seconds: Int): String = when {
    seconds % 86400 == 0 -> pluralStringResource(R.plurals.poll_days, seconds / 86400, seconds / 86400)
    seconds % 3600 == 0 -> pluralStringResource(R.plurals.poll_hours, seconds / 3600, seconds / 3600)
    else -> pluralStringResource(R.plurals.poll_minutes, seconds / 60, seconds / 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PollEditor(poll: EventPoll, enabled: Boolean, update: (EventPoll) -> Unit) {
    fun options(change: MutableList<String>.() -> Unit) =
        update(poll.copy(options = poll.options.toMutableList().apply(change)))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        poll.options.forEachIndexed { index, option ->
            // An option that is still empty is unfinished, not wrong.
            val problem = poll.problem(index).takeIf { it != OptionProblem.EMPTY }
            OutlinedTextField(
                option,
                { value -> options { set(index, value) } },
                Modifier.fillMaxWidth(),
                enabled = enabled,
                singleLine = true,
                label = { Text(stringResource(R.string.drafts_option, index + 1)) },
                isError = problem != null,
                supportingText = {
                    if (problem == OptionProblem.REPEATED) {
                        Text(stringResource(R.string.poll_repeated))
                    } else {
                        Text(stringResource(R.string.compose_counter, option.trim().points, OPTION_LIMIT))
                    }
                },
                trailingIcon = if (poll.options.size <= 2) {
                    null
                } else {
                    {
                        IconButton({ options { removeAt(index) } }, enabled = enabled) {
                            Icon(Icons.Outlined.Close, stringResource(R.string.drafts_remove, index + 1))
                        }
                    }
                },
            )
        }
        if (poll.options.size < 4) {
            TextButton({ options { add("") } }, enabled = enabled) { Text(stringResource(R.string.drafts_add)) }
        }
        var open by rememberSaveable { mutableStateOf(false) }
        ExposedDropdownMenuBox(open, { open = it && enabled }) {
            OutlinedTextField(
                pollDuration(poll.seconds),
                {},
                Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
                readOnly = true,
                enabled = enabled,
                label = { Text(stringResource(R.string.poll_duration)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            )
            ExposedDropdownMenu(open, { open = false }) {
                durations.forEach { seconds ->
                    DropdownMenuItem(text = { Text(pollDuration(seconds)) }, onClick = {
                        open = false
                        update(poll.copy(seconds = seconds))
                    })
                }
            }
        }
        PollSwitch(R.string.drafts_multiple, poll.multiple, enabled) { update(poll.copy(multiple = it)) }
        PollSwitch(R.string.drafts_totals, poll.hideTotals, enabled) { update(poll.copy(hideTotals = it)) }
    }
}

@Composable
private fun PollSwitch(label: Int, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f).padding(vertical = 12.dp))
        Switch(checked, null, enabled = enabled)
    }
}

/** The people a direct post reaches: those its text mentions. */
@Composable
internal fun Recipients(view: ComposeViewModel, draft: PostDraft, enabled: Boolean) {
    val handles = directHandles(draft.text)
    if (handles.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            handles.forEach { who ->
                InputChip(
                    selected = false,
                    enabled = enabled,
                    onClick = { view.edit(draft.copy(text = draft.text.withoutRecipient(who))) },
                    label = { Text(who) },
                    trailingIcon = {
                        Icon(
                            Icons.Outlined.Close,
                            stringResource(R.string.compose_remove_recipient, who),
                            Modifier.size(18.dp),
                        )
                    },
                )
            }
        }
    }
    val search = view.search
    OutlinedTextField(
        search.query,
        view::search,
        Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(stringResource(R.string.compose_to)) },
        trailingIcon = {
            if (search.query.isNotBlank() && search.people == null && !search.failed) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        },
    )
    if (search.failed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.compose_search_failed),
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.error,
            )
            TextButton({ view.search(search.query) }) { Text(stringResource(R.string.compose_retry)) }
        }
    }
    val people = search.people ?: return
    if (people.isEmpty()) Hint(stringResource(R.string.compose_not_found))
    people.filter { it.handle !in handles }.take(MATCHES).forEach { account ->
        PersonRow(account) {
            view.edit(draft.copy(text = "${account.handle} ${draft.text}"))
            view.search("")
        }
    }
}

/** The text without the mention of [handle], but with those of longer handles that start like it. */
internal fun String.withoutRecipient(handle: String): String =
    replace(Regex("(?<![\\w@])" + Regex.escape(handle) + "(?![A-Za-z0-9_@]|\\.[A-Za-z0-9])"), "").trimStart()

private const val MATCHES = 8

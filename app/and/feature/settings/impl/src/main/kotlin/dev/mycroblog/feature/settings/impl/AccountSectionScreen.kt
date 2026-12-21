package dev.mycroblog.feature.settings.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountItem
import dev.mycroblog.core.model.AccountPage
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerNavigation
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class AccountToolsViewModel @Inject constructor(val tools: AccountTools) : ViewModel()

@Composable
internal fun AccountSectionScreen(
    context: ReaderContext,
    section: AccountSection,
    back: () -> Unit,
    preferences: PreferenceGroup? = null,
) {
    val model = hiltViewModel<AccountToolsViewModel>()
    BackHandler(onBack = back)
    key(context, section, preferences) {
        AccountPageView(context, section, model.tools, back, preferences?.label ?: section.label(), preferences)
    }
}

@Composable
fun SupportersScreen(context: ReaderContext, navigation: ServerNavigation, up: (() -> Unit)?) {
    val model = hiltViewModel<AccountToolsViewModel>()
    val sections = buildList {
        if (navigation.plans) add(AccountSection.PLANS)
        if (navigation.tips) add(AccountSection.TIPS)
        if (navigation.supporters) add(AccountSection.SUPPORTERS)
    }
    var selected by rememberSaveable { mutableStateOf<AccountSection?>(null) }
    val current = selected?.takeIf { it in sections } ?: sections.firstOrNull() ?: return
    key(context, current) {
        AccountPageView(context, current, model.tools, up, title = R.string.tools_supporters) {
            FlowRow {
                sections.forEach {
                    FilterChip(selected = current == it, onClick = {
                        selected = it
                    }, label = { Text(stringResource(it.label())) })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountPageView(
    context: ReaderContext,
    section: AccountSection,
    tools: AccountTools,
    back: (() -> Unit)?,
    title: Int = section.label(),
    preferences: PreferenceGroup? = null,
    header: (@Composable () -> Unit)? = null,
) {
    var page by remember { mutableStateOf(AccountPage(emptyList())) }
    var pending by remember { mutableStateOf<Pair<AccountItem, AccountButton>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val updateDisplay = dev.mycroblog.core.designsystem.LocalUpdateDisplay.current

    fun load(cursor: String? = null, before: suspend () -> Unit = {}) {
        if (busy) return
        busy = true
        failed = false
        unavailable = false
        scope.launch {
            try {
                before()
                val result = tools.page(context, section, cursor)
                result.options?.let(updateDisplay)
                page = if (cursor == null) result else AccountPage(page.items + result.items, result.cursor)
            } catch (error: CancellationException) {
                throw error
            } catch (_: dev.mycroblog.core.model.AccountToolUnavailable) {
                unavailable = true
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { load() }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(title)) },
            navigationIcon = { if (back != null) NavigateUpButton(back) },
            actions = {
                TextButton(onClick = { load() }, enabled = !busy) { Text(stringResource(R.string.tools_retry)) }
            },
        )
    }) { padding ->
        LazyColumn(contentPadding = padding) {
            if (header != null) item { header() }
            val note = when {
                preferences == PreferenceGroup.WRITING -> R.string.pref_instructions
                section == AccountSection.REQUESTS -> R.string.pref_rule_explain
                else -> null
            }
            if (note != null) {
                item {
                    Text(stringResource(note), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (busy) item { LinearProgressIndicator() }
            if (unavailable) item { Text(stringResource(R.string.tools_unavailable)) }
            val web = when (section) {
                AccountSection.RETENTION -> "account/auto-delete"
                AccountSection.ALIASES -> "account/aliases"
                AccountSection.MEMBERSHIP, AccountSection.PLANS -> "supporter"
                AccountSection.TIPS -> "supporter/tip"
                AccountSection.EMOJIS, AccountSection.EMOJI_REQUESTS -> "custom-emojis"
                else -> null
            }
            if (web != null) item { BrowserSetting(context.origin, web, R.string.tools_manage_web) }
            if (failed) item { Text(stringResource(R.string.tools_failed)) }
            val add = when (section) {
                AccountSection.DOMAINS -> AccountButton.MUTE
                else -> null
            }
            if (add != null) {
                item {
                    val title = stringResource(add.label())
                    TextButton(onClick = { pending = AccountItem(title) to add }, enabled = !busy) { Text(title) }
                }
            }
            if (!failed && !busy && !unavailable &&
                page.items.isEmpty()
            ) {
                item { Text(stringResource(R.string.tools_empty)) }
            }
            items(page.items.filter { preferences == null || PreferenceGroup.of(it.target) == preferences }) { row ->
                val toggle = row.toggle
                val checked = row.checked
                val title = row.titleFor(section)
                val detail = row.detailFor(section)
                fun change() {
                    if (toggle != null) load { tools.apply(context, section, row.target, toggle) }
                }
                val singleSwitch = toggle != null && checked != null && row.buttons.size == 1
                ListItem(
                    modifier = if (singleSwitch) {
                        Modifier.toggleable(
                            value = checked == true,
                            role = Role.Switch,
                            enabled = !busy,
                            onValueChange = { change() },
                        )
                    } else {
                        Modifier
                    },
                    content = { if (singleSwitch) Text(title) else SelectionContainer { Text(title) } },
                    trailingContent = {
                        if (checked != null) {
                            Switch(
                                checked = checked,
                                onCheckedChange = if (singleSwitch) {
                                    null
                                } else {
                                    { _ ->
                                        change()
                                    }
                                },
                                enabled = !busy,
                            )
                        }
                    },
                    supportingContent = {
                        Column {
                            if (detail.isNotBlank() && !(toggle != null && detail in listOf("On", "Off"))) {
                                SelectionContainer { Text(detail) }
                            }
                            FlowRow {
                                if (section == AccountSection.ABOUT && row.target.isNotEmpty()) {
                                    TextButton(onClick = { links.openUri(row.target) }) {
                                        Text(stringResource(R.string.tools_open))
                                    }
                                }
                                row.buttons.filterNot { it == toggle }.forEach { action ->
                                    TextButton(onClick = { pending = row to action }, enabled = !busy) {
                                        Text(stringResource(action.label()))
                                    }
                                }
                            }
                        }
                    },
                )
            }
            if (page.cursor != null) {
                item {
                    TextButton(enabled = !busy, onClick = {
                        load(page.cursor)
                    }) { Text(stringResource(R.string.tools_more)) }
                }
            }
        }
    }
    pending?.let { (row, button) ->
        if (button == AccountButton.REQUEST_EMOJI || button == AccountButton.REPLACE_IMAGE) {
            val target = row.target.takeIf { button == AccountButton.REPLACE_IMAGE }
            EmojiRequestForm(context, tools, target, { pending = null }) {
                pending = null
                load()
            }
        } else {
            AccountConfirmation(section, row, button, { pending = null }) { value ->
                pending = null
                load { tools.apply(context, section, row.target, button, value.trim()) }
            }
        }
    }
}

@Composable
private fun AccountConfirmation(
    section: AccountSection,
    row: AccountItem,
    action: AccountButton,
    cancel: () -> Unit,
    submit: (String) -> Unit,
) {
    var input by remember { mutableStateOf(row.detail) }
    val edit = action in listOf(AccountButton.MUTE, AccountButton.ALIAS, AccountButton.EDIT)
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(row.titleFor(section)) },
        text = {
            when {
                edit -> {
                    val prompt = if (section != AccountSection.PUBLISHING) {
                        null
                    } else {
                        when (row.target) {
                            "locale", "language" -> R.string.pref_hint_locale
                            "zone" -> R.string.pref_hint_zone
                            "languages" -> R.string.pref_hint_languages
                            else -> null
                        }
                    }
                    OutlinedTextField(input, { input = it }, singleLine = true, supportingText = {
                        if (prompt != null) Text(stringResource(prompt))
                    })
                }

                row.choices.isNotEmpty() -> Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                    row.choices.forEach { value ->
                        TextButton(onClick = { submit(value) }) { Text(row.displayChoice(value)) }
                    }
                }

                else -> Text(row.detailFor(section))
            }
        },
        confirmButton = {
            if (row.choices.isEmpty()) {
                TextButton(
                    onClick = { submit(input) },
                    enabled =
                        !edit || action == AccountButton.EDIT || input.isNotBlank(),
                ) {
                    Text(stringResource(if (edit) R.string.tools_save else action.label()))
                }
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.tools_cancel)) } },
    )
}

@Composable
fun PublicInformation(select: (AccountSection) -> Unit) {
    FlowRow {
        for (section in listOf(
            AccountSection.ABOUT,
            AccountSection.COSTS,
            AccountSection.INCOME,
            AccountSection.RATES,
            AccountSection.RESTRICTIONS,
        )) {
            TextButton(onClick = { select(section) }) { Text(stringResource(section.label())) }
        }
    }
}

@Composable
fun InformationPage(context: ReaderContext, section: AccountSection, back: () -> Unit) {
    AccountSectionScreen(context, section, back)
}

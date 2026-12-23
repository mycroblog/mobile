package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.ChoiceDialog
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.pageFooter

/** What a section says while it has no entries, and what the reader can do about it. */
internal class EmptySection<T>(
    val title: String,
    val message: String? = null,
    val action: String? = null,
    val onAction: () -> Unit = {},
    val isEmpty: (T) -> Boolean,
)

/**
 * The screen of a [section]: its first load, its failure, that it is [empty], or its rows ([content]), refreshed by a
 * pull. It says why a change was taken back, unless something above it [does][coveredBySheet].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T : Any> SectionScreen(
    title: String,
    section: Section<T>,
    up: (() -> Unit)?,
    empty: EmptySection<T>? = null,
    coveredBySheet: Boolean = false,
    actions: @Composable RowScope.(T) -> Unit = {},
    content: LazyListScope.(T, SectionState<T>) -> Unit,
) {
    val state by section.uiState.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(section) { section.start() }
    val rejected = state.rejected.takeUnless { coveredBySheet }?.let { failureMessage(it) }
    LaunchedEffect(rejected) {
        if (rejected != null) {
            snackbars.showSnackbar(rejected)
            section.acknowledge()
        }
    }
    val value = state.value
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { if (up != null) NavigateUpButton(up) },
                actions = { if (value != null) actions(value) },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding ->
        val failure = state.failure
        when {
            value != null -> Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                if (failure != null) FailureBanner(failure, section::refresh)
                PullToRefreshBox(state.loading, section::refresh, Modifier.fillMaxSize()) {
                    if (empty?.isEmpty(value) == true) {
                        StateMessage(
                            empty.title,
                            message = empty.message,
                            action = empty.action,
                            onAction = empty.onAction,
                        )
                    } else {
                        val list = rememberLazyListState()
                        LoadOlderAtEnd(
                            list,
                            section.hasOlder && !state.loadingOlder && state.olderFailure == null,
                            section::loadOlder,
                        )
                        ReadingList(
                            Modifier.fillMaxSize(),
                            list,
                            PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp),
                        ) {
                            content(value, state)
                            pageFooter(state.loadingOlder, state.olderFailure, section::loadOlder)
                        }
                    }
                }
            }

            state.unavailable -> StateMessage(
                stringResource(R.string.tools_unavailable),
                Modifier.padding(padding),
            )

            failure != null && !state.loading -> FailureState(failure, section::refresh, Modifier.padding(padding))

            else -> LoadingState(Modifier.padding(padding))
        }
    }
}

/** A sentence above the rows it explains. */
@Composable
internal fun Note(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A setting with its value below; a tap opens what changes it. */
@Composable
internal fun ValueRow(title: String, value: String, enabled: Boolean = true, onClick: (() -> Unit)? = null) {
    ListItem(
        modifier = if (onClick == null) Modifier else Modifier.clickable(enabled, onClick = onClick),
        supportingContent = { Text(value) },
    ) { Text(title) }
}

/** A setting that is on or off. While it is [busy] it waits for the server. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        modifier = modifier.toggleable(
            checked,
            enabled = enabled && !busy,
            role = Role.Switch,
            onValueChange = onChange,
        ),
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = { Switch(checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(title) }
}

/** A setting with a few [options], which a tap shows with the current one marked. */
@Composable
internal fun <T : Any> ChoiceRow(
    title: String,
    options: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    onChoose: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    ValueRow(title, selected?.let { label(it) } ?: stringResource(R.string.pref_unknown)) { open = true }
    if (open) {
        ChoiceDialog(
            title,
            options,
            selected,
            label,
            onChoose = {
                open = false
                if (it != selected) onChoose(it)
            },
            onDismiss = { open = false },
        )
    }
}

/** A page of a server that opens in the browser. */
@Composable
internal fun BrowserRow(url: String, title: String, icon: ImageVector? = null) {
    val browser = LocalUriHandler.current
    var failed by remember(url) { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clickable {
            failed = try {
                browser.openUri(url)
                false
            } catch (_: IllegalArgumentException) {
                true
            }
        },
        leadingContent = icon?.let { { Icon(it, null) } },
        // Without a browser the address is all the app can give.
        supportingContent = if (failed) ({ Text(url) }) else null,
        trailingContent = {
            Icon(
                Icons.AutoMirrored.Outlined.OpenInNew,
                stringResource(R.string.account_opens_browser),
                Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) { Text(title) }
}

/** The end of a row whose change is on its way, in the place of its button. */
@Composable
internal fun RowProgress() {
    Box(Modifier.padding(12.dp)) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
}

/**
 * Edits one text in a dialog that stays open until the server accepted it: [save] says how that stands, with what it
 * refused beside the field. [problem] says what is wrong with a text before it is sent.
 */
@Composable
internal fun TextDialog(
    title: String,
    label: String,
    initial: String,
    save: Save?,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
    confirm: String = stringResource(R.string.tools_save),
    hint: String? = null,
    allowBlank: Boolean = false,
    problem: @Composable (String) -> String? = { null },
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val sending = save == Save.Sending
    LaunchedEffect(save) { if (save == Save.Done) onClose() }
    val wrong = problem(text.trim())
    val refused = (save as? Save.Failed)?.let { failureMessage(it.failure) }
    AlertDialog(
        onDismissRequest = { if (!sending) onClose() },
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    text,
                    { text = it },
                    Modifier.fillMaxWidth(),
                    enabled = !sending,
                    label = { Text(label) },
                    isError = wrong != null || refused != null,
                    supportingText = (wrong ?: refused ?: hint)?.let {
                        { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    },
                    singleLine = true,
                )
                if (sending) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(text.trim()) },
                enabled = !sending && wrong == null && (allowBlank || text.isNotBlank()),
            ) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClose, enabled = !sending) { Text(stringResource(R.string.tools_cancel)) }
        },
    )
}

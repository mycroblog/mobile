package dev.mycroblog.core.designsystem

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import dev.mycroblog.core.model.TimelineFailure

/**
 * A full-screen form. It stays open while it is [sending] and after a [failure], and asks before it drops what was
 * [changed]. The caller keeps the fields in saved state and closes it once the server has accepted them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormScreen(
    title: String,
    confirm: String,
    changed: Boolean,
    canConfirm: Boolean,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    sending: Boolean = false,
    failure: TimelineFailure? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var discarding by rememberSaveable { mutableStateOf(false) }
    val close = {
        when {
            sending -> Unit
            changed -> discarding = true
            else -> onClose()
        }
    }
    BackHandler(enabled = changed || sending, onBack = close)
    if (discarding) {
        ConfirmDialog(
            title = stringResource(R.string.form_discard_title),
            confirm = stringResource(R.string.form_discard),
            dismiss = stringResource(R.string.form_keep_editing),
            destructive = true,
            onConfirm = {
                discarding = false
                onClose()
            },
            onDismiss = { discarding = false },
        )
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = close, enabled = !sending) {
                        Icon(Icons.Filled.Close, stringResource(R.string.form_close))
                    }
                },
                actions = {
                    TextButton(onClick = onConfirm, enabled = canConfirm && !sending) { Text(confirm) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failure != null) {
                Text(
                    failureMessage(failure),
                    Modifier.readingColumn().padding(16.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).readingColumn().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

/** Shows a [FormScreen] over the whole window, for a form that is opened from a menu or a button of any screen. */
@Composable
fun FormDialog(onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        // The form itself answers back while it holds changes.
        onDismissRequest = onClose,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val lightBars = MaterialTheme.colorScheme.surface.luminance() > HALF_LUMINANCE
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            // The window is edge to edge, so the system's icons lie on the form.
            WindowCompat.getInsetsController(window, view).run {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
        content()
    }
}

private const val HALF_LUMINANCE = 0.5f

/** Asks before an action. [title] names what it acts on, and [confirm] says the action. */
@Composable
fun ConfirmDialog(
    title: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    message: String? = null,
    dismiss: String = stringResource(android.R.string.cancel),
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = message?.let { { Text(it) } },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirm,
                    color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}

/** Chooses one of a few [options], with the [selected] one marked; a tap chooses it. */
@Composable
fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    onChoose: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEach { option -> RadioRow(label(option), option == selected) { onChoose(option) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** One choice of a group that allows one. Put the rows in a `selectableGroup`. */
@Composable
fun RadioRow(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderSource
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the settings show: the accounts and the one shown, and the server read without an account. */
data class SettingsUiState(
    /** The accounts signed in to, in the order they were added. */
    val accounts: List<SignedInAccount> = emptyList(),
    /** The key of the context of the shown account, or null when none is shown. */
    val shownKey: String? = null,
    /** The host of the server read without an account, or null when none is chosen. */
    val server: String? = null,
    val reader: dev.mycroblog.core.model.ReaderContext? = null,
)

/** The state of the settings: the accounts, and switching to one or signing one out. */
@HiltViewModel
class SettingsViewModel @Inject constructor(private val accounts: Accounts, readers: ReaderSource) : ViewModel() {
    val uiState: StateFlow<SettingsUiState> = combine(accounts.accounts, accounts.shown, readers.reader) {
            list,
            shown,
            reader,
        ->
        SettingsUiState(
            accounts = list,
            shownKey = (shown as? ShownContext.SignedIn)?.account?.context?.key,
            server = reader?.server?.host,
            reader = reader?.context,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), SettingsUiState())

    /** Shows [account]. */
    fun switchTo(account: SignedInAccount) {
        viewModelScope.launch { accounts.show(account) }
    }

    /** Signs [account] out (ADR-0007 §6). */
    fun signOut(account: SignedInAccount) {
        viewModelScope.launch { accounts.signOut(account) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/** The settings with their ViewModel. */
@Composable
internal fun SettingsRoute(
    onNavigation: () -> Unit,
    onChangeServer: () -> Unit,
    onAddAccount: () -> Unit,
    onSignIn: (ServerAddress) -> Unit,
    onUp: (() -> Unit)?,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selected = uiState.accounts.firstOrNull { it.context.key == uiState.shownKey && !it.needsSignIn }
    val context = selected?.context ?: uiState.reader
    var section by rememberSaveable(context?.key) { mutableStateOf<AccountSection?>(null) }
    val current = section
    if (current != null && context != null) {
        AccountSectionScreen(context, current) { section = null }
        return
    }
    SettingsScreen(
        uiState = uiState,
        onChangeServer = onChangeServer,
        onAddAccount = onAddAccount,
        onSwitch = viewModel::switchTo,
        onSignIn = onSignIn,
        onSignOut = viewModel::signOut,
        onNavigation = if (selected != null) onNavigation else null,
        onSection = if (context != null) { value -> section = value } else null,
        onUp = onUp,
    )
}

/**
 * The settings: the accounts ([SettingsUiState.accounts]), the shown one marked, with switching to one ([onSwitch]),
 * signing in again to one that must ([onSignIn]), signing one out after a confirmation ([onSignOut]), and adding
 * another ([onAddAccount]). Without an account, the server being read, with the action that changes it
 * ([onChangeServer]). With [onUp], it has an Up button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onChangeServer: () -> Unit,
    modifier: Modifier = Modifier,
    onAddAccount: () -> Unit = {},
    onSwitch: (SignedInAccount) -> Unit = {},
    onSignIn: (ServerAddress) -> Unit = {},
    onSignOut: (SignedInAccount) -> Unit = {},
    onNavigation: (() -> Unit)? = null,
    onSection: ((AccountSection) -> Unit)? = null,
    onUp: (() -> Unit)? = null,
) {
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
            )
        },
    ) { padding ->
        LazyColumn(contentPadding = padding) {
            item { SectionHeader(stringResource(R.string.settings_accounts_section)) }
            items(uiState.accounts, key = { it.context.key }) { account ->
                AccountItem(
                    account = account,
                    shown = account.context.key == uiState.shownKey,
                    onClick = {
                        val server = ServerAddress.parse(account.origin)
                        if (account.needsSignIn && server != null) onSignIn(server) else onSwitch(account)
                    },
                    onSignOut = { confirming = account.context.key },
                )
            }
            item {
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Add, contentDescription = null) },
                    modifier = Modifier.clickable(onClick = onAddAccount),
                ) {
                    Text(stringResource(R.string.settings_add_account))
                }
            }
            item { DisplaySettings() }
            if (onNavigation != null) {
                item {
                    ListItem(modifier = Modifier.clickable(onClick = onNavigation)) {
                        Text(stringResource(R.string.tools_navigation))
                    }
                }
            }
            if (onSection != null) {
                val current = uiState.accounts.firstOrNull { it.context.key == uiState.shownKey && !it.needsSignIn }
                if (current != null) item { BrowserSettings(current.origin) }
                if (current == null) item { PublicInformation(onSection) }
                if (current != null) {
                    val server = current.navigation
                    val sections = AccountSection.entries.filter {
                        when (it) {
                            AccountSection.SESSIONS, AccountSection.APPS, AccountSection.INVITES -> false

                            AccountSection.MEMBERSHIP, AccountSection.PLANS, AccountSection.LISTING ->
                                server?.plans !=
                                    false

                            AccountSection.TIPS -> server?.tips != false

                            AccountSection.SUPPORTERS -> server?.supporters != false

                            else -> true
                        }
                    }
                    items(sections) { section ->
                        ListItem(modifier = Modifier.clickable { onSection(section) }) {
                            Text(stringResource(section.label()))
                        }
                    }
                }
            }
            if (uiState.accounts.isEmpty()) {
                item { SectionHeader(stringResource(R.string.settings_server_section)) }
                item { ServerItem(uiState.server, onChangeServer) }
            }
        }
    }
    val account = uiState.accounts.firstOrNull { it.context.key == confirming }
    if (account != null) {
        SignOutDialog(
            account = account,
            onConfirm = {
                confirming = null
                onSignOut(account)
            },
            onDismiss = { confirming = null },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    ListItem(modifier = Modifier.semantics { heading() }) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** An account: its name and handle, marked when it is the one shown, and a menu with "Sign out". */
@Composable
private fun AccountItem(account: SignedInAccount, shown: Boolean, onClick: () -> Unit, onSignOut: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        leadingContent = {
            Icon(
                if (shown) Icons.Filled.CheckCircle else Icons.Filled.AccountCircle,
                contentDescription = null,
                tint = if (shown) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        supportingContent = {
            Text(
                if (account.needsSignIn) {
                    stringResource(R.string.settings_account_needs_sign_in, account.handle.isolated())
                } else {
                    account.handle
                },
                style = MaterialTheme.typography.bodyMedium.copy(
                    textDirection = if (account.needsSignIn) TextDirection.Content else TextDirection.Ltr,
                ),
                color = MaterialTheme.colorScheme.run { if (account.needsSignIn) error else onSurfaceVariant },
            )
        },
        trailingContent = {
            Box {
                // The list item lowers the minimum touch target of its trailing content by its padding, which is not
                // part of the button: the button keeps the full 48dp.
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides MinimumTouchTarget) {
                    IconButton(onClick = { menu = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.settings_account_options, account.handle),
                        )
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_sign_out)) },
                        onClick = {
                            menu = false
                            onSignOut()
                        },
                    )
                }
            }
        },
        modifier = Modifier
            .semantics { selected = shown }
            .clickable(onClick = onClick),
    ) {
        Text(account.displayName)
    }
}

@Composable
private fun ServerItem(server: String?, onChangeServer: () -> Unit) {
    ListItem(
        supportingContent = {
            Text(
                text = server ?: stringResource(R.string.settings_no_server),
                // A host reads left to right in every language.
                style = MaterialTheme.typography.bodyMedium.copy(
                    textDirection = if (server != null) TextDirection.Ltr else TextDirection.Content,
                ),
            )
        },
        modifier = Modifier.clickable(onClick = onChangeServer),
    ) {
        Text(stringResource(if (server != null) R.string.settings_change_server else R.string.settings_choose_server))
    }
}

/** The smallest touch target of a control (Material Design, Android accessibility). */
private val MinimumTouchTarget = 48.dp

/** Asks before signing [account] out: what it removes from the device. */
@Composable
private fun SignOutDialog(account: SignedInAccount, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            // Accessibility services read the title without the word joiners that keep the handle on one line.
            val read = stringResource(R.string.settings_sign_out_title, account.handle.isolated())
            Text(
                stringResource(R.string.settings_sign_out_title, account.handle.unbroken().isolated()),
                modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(read) },
            )
        },
        text = { Text(stringResource(R.string.settings_sign_out_message)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.settings_sign_out)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/**
 * An account's handle with a word joiner (U+2060) between its characters, so that a line breaks before it rather than
 * inside it, unless it is too long for a line of its own.
 */
private fun String.unbroken(): String {
    val points = codePoints().toArray()
    return points.joinToString("\u2060") { String(Character.toChars(it)) }
}

/** An account's handle as a left-to-right isolate in the sentence it is put in. */
private fun String.isolated(): String = "\u2066$this\u2069"

@Composable
private fun BrowserSettings(origin: String) {
    var expanded by rememberSaveable(origin) { mutableStateOf(false) }
    androidx.compose.foundation.layout.Column {
        ListItem(modifier = Modifier.clickable { expanded = !expanded }) { Text(stringResource(R.string.tools_web)) }
        if (expanded) {
            BrowserSetting(origin, "security", R.string.tools_web_security)
            BrowserSetting(origin, "security/passkey", R.string.tools_web_security_passkey)
            BrowserSetting(origin, "security/two-factor", R.string.tools_web_security_two_factor)
            BrowserSetting(origin, "security/password", R.string.tools_web_security_password)
            BrowserSetting(origin, "account/export", R.string.tools_web_account_export)
            BrowserSetting(origin, "account/import", R.string.tools_web_account_import)
            BrowserSetting(origin, "account/move", R.string.tools_web_account_move)
            BrowserSetting(origin, "account/auto-delete", R.string.tools_web_account_auto_delete)
            BrowserSetting(origin, "account/status", R.string.tools_web_status)
            BrowserSetting(origin, "account/deactivate", R.string.tools_web_deactivate)
            BrowserSetting(origin, "account/delete", R.string.tools_web_delete)
            BrowserSetting(origin, "linked-accounts", R.string.tools_web_linked)
            BrowserSetting(origin, "invites", R.string.tools_invites)
            BrowserSetting(origin, "apps", R.string.tools_web_apps)
        }
    }
}

@Composable
internal fun BrowserSetting(origin: String, path: String, @androidx.annotation.StringRes label: Int) {
    val handler = androidx.compose.ui.platform.LocalUriHandler.current
    val url = origin.trimEnd('/') + "/settings/" + path
    var failed by remember(url) { mutableStateOf(false) }
    TextButton(onClick = {
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            failed = true
        }
    }) { Text(stringResource(label)) }
    if (failed) Text(url)
}

package dev.mycroblog.feature.settings.impl

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_APP_LOCALE_SETTINGS
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import dev.mycroblog.core.designsystem.MotionImage
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReaderSource
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.SignedInAccount
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val loaded: Boolean = false,
)

/** Where signing an account out is. */
enum class SignOutStatus { Idle, InProgress, Failed, Done }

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
            loaded = true,
            shownKey = (shown as? ShownContext.SignedIn)?.account?.context?.key,
            server = reader?.server?.host,
            reader = reader?.context,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), SettingsUiState())

    fun switchGuest(context: ReaderContext) = store { accounts.showGuest(context) }

    /** Shows [account]. */
    fun switchTo(account: SignedInAccount) = store { accounts.show(account) }

    private val leaving = MutableStateFlow<SignOutStatus>(SignOutStatus.Idle)
    val signOutStatus: StateFlow<SignOutStatus> = leaving.asStateFlow()

    /** Signs [account] out (ADR-0007 §6). */
    fun signOut(account: SignedInAccount) {
        if (leaving.value == SignOutStatus.InProgress) return
        leaving.value = SignOutStatus.InProgress
        viewModelScope.launch {
            leaving.value = try {
                accounts.signOut(account)
                SignOutStatus.Done
            } catch (_: IOException) {
                SignOutStatus.Failed
            }
        }
    }

    /** The question about signing out closed. */
    fun signOutClosed() {
        leaving.value = SignOutStatus.Idle
    }

    private fun store(change: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                change()
            } catch (_: IOException) {
                // The device's storage refused: what was shown before stays.
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

internal val SettingsUiState.selected: SignedInAccount?
    get() = accounts.firstOrNull { it.context.key == shownKey && !it.needsSignIn }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsRoute(
    onNavigation: () -> Unit,
    onUp: (() -> Unit)?,
    appIconSetting: @Composable () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.settings_title)) },
            navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
        )
    }) { padding ->
        LazyColumn(state = rememberTabListState(), contentPadding = padding) {
            item { DisplaySettings() }
            item { appIconSetting() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item { LanguageSetting() }
            }
            uiState.selected?.let { account ->
                item {
                    ListItem(
                        supportingContent = {
                            Text(stringResource(R.string.appearance_saved_for, account.handle.isolated()))
                        },
                        modifier = Modifier.clickable(onClick = onNavigation),
                    ) { Text(stringResource(R.string.tools_navigation)) }
                }
            }
        }
    }
}

@androidx.annotation.RequiresApi(33)
@Composable
private fun LanguageSetting() {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clickable {
            val address = Uri.fromParts("package", context.packageName, null)
            val intent = Intent(ACTION_APP_LOCALE_SETTINGS, address)
            try {
                context.startActivity(intent)
                failed = false
            } catch (_: ActivityNotFoundException) {
                failed = true
            } catch (_: SecurityException) {
                failed = true
            }
        },
        supportingContent = {
            if (failed) Text(stringResource(R.string.appearance_language_failed))
        },
    ) {
        Text(stringResource(R.string.appearance_language))
    }
}

/** Lives in the current context. Always dismiss before changing contexts so it stays closed on return. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSwitcher(
    onDismiss: () -> Unit,
    onAppSettings: () -> Unit,
    onAddAccount: () -> Unit,
    onSignIn: (ServerAddress) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    var information by rememberSaveable { mutableStateOf<AccountSection?>(null) }
    val guest = uiState.reader
    val here = uiState.accounts.firstOrNull { it.context.key == uiState.shownKey }?.origin ?: guest?.origin
    val current = information?.takeIf { it == AccountSection.ABOUT || it == AccountSection.RESTRICTIONS }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        if (guest != null && current != null && uiState.shownKey == null) {
            InformationPage(guest, current) { information = null }
        } else {
            LazyColumn {
                item { SectionHeader(stringResource(R.string.switch_account)) }
                items(uiState.accounts, key = { it.context.key }) { account ->
                    AccountItem(
                        account = account,
                        shown = account.context.key == uiState.shownKey,
                        onClick = {
                            onDismiss()
                            if (account.needsSignIn) {
                                ServerAddress.parse(account.origin)?.let(onSignIn)
                            } else if (account.context.key != uiState.shownKey) {
                                viewModel.switchTo(account)
                            }
                        },
                        onSignOut = { confirming = account.context.key },
                    )
                }
                if (guest != null) {
                    item {
                        ListItem(
                            supportingContent = { Text(guest.origin.substringAfter("://")) },
                            trailingContent = {
                                if (uiState.shownKey == null) Icon(Icons.Filled.CheckCircle, null)
                            },
                            modifier = Modifier.semantics { selected = uiState.shownKey == null }.clickable {
                                onDismiss()
                                viewModel.switchGuest(guest)
                            },
                        ) { Text(stringResource(R.string.guest_browsing)) }
                    }
                }
                here?.let(ServerAddress::parse)?.let { address ->
                    item {
                        ListItem(
                            modifier = Modifier.clickable {
                                onDismiss()
                                onSignIn(address)
                            },
                        ) { Text(stringResource(R.string.switch_sign_in_here, address.host.isolated())) }
                    }
                }
                item {
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Add, contentDescription = null) },
                        modifier = Modifier.clickable {
                            onDismiss()
                            onAddAccount()
                        },
                    ) { Text(stringResource(R.string.settings_add_account)) }
                }
                item {
                    ListItem(
                        leadingContent = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        modifier = Modifier.testTag("app-settings").clickable {
                            onDismiss()
                            onAppSettings()
                        },
                    ) { Text(stringResource(R.string.settings_title)) }
                }
                if (guest != null) {
                    item { SectionHeader(stringResource(R.string.settings_server_section)) }
                    item {
                        ServerItem(uiState.server) {
                            onDismiss()
                            onAddAccount()
                        }
                    }
                    if (uiState.shownKey == null) item { PublicInformation(guest) { information = it } }
                }
            }
        }
    }
    val account = uiState.accounts.firstOrNull { it.context.key == confirming }
    val signOut by viewModel.signOutStatus.collectAsStateWithLifecycle()
    LaunchedEffect(signOut) {
        if (signOut == SignOutStatus.Done) {
            viewModel.signOutClosed()
            onDismiss()
        }
    }
    if (account != null) {
        SignOutDialog(
            account = account,
            status = signOut,
            onConfirm = { viewModel.signOut(account) },
            onDismiss = {
                confirming = null
                viewModel.signOutClosed()
            },
        )
    }
}

@Composable
internal fun SectionHeader(text: String) {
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
            val image = Modifier.size(40.dp).clip(CircleShape)
            if (account.avatar == null) {
                Icon(Icons.Filled.AccountCircle, null, image, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                MotionImage(
                    account.avatar,
                    null,
                    image,
                    contentScale = ContentScale.Crop,
                    error = androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.Filled.AccountCircle),
                )
            }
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
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (shown) Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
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
private fun SignOutDialog(
    account: SignedInAccount,
    status: SignOutStatus,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val busy = status == SignOutStatus.InProgress || status == SignOutStatus.Done
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            // Accessibility services read the title without the word joiners that keep the handle on one line.
            val read = stringResource(R.string.settings_sign_out_title, account.handle.isolated())
            Text(
                stringResource(R.string.settings_sign_out_title, account.handle.unbroken().isolated()),
                modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(read) },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.settings_sign_out_message))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status == SignOutStatus.Failed) {
                    Text(
                        stringResource(R.string.settings_sign_out_failed),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                Text(stringResource(R.string.settings_sign_out), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.settings_cancel)) }
        },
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
internal fun BrowserSetting(origin: String, path: String, @androidx.annotation.StringRes label: Int) {
    BrowserLink(origin.trimEnd('/') + "/settings/" + path, label)
}

@Composable
internal fun ServerFinances(origin: String) {
    BrowserLink(origin.trimEnd('/') + "/about/costs", R.string.server_finances_web)
}

@Composable
internal fun BrowserLink(url: String, @androidx.annotation.StringRes label: Int) {
    val handler = androidx.compose.ui.platform.LocalUriHandler.current
    val browser = stringResource(R.string.account_open_web)
    var failed by remember(url) { mutableStateOf(false) }
    TextButton(onClick = {
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            failed = true
        }
    }) {
        Text(stringResource(label))
        Text(" ↗", modifier = Modifier.clearAndSetSemantics { contentDescription = browser })
    }
    if (failed) Text(url)
}

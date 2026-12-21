package dev.mycroblog.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.model.LoginLink
import dev.mycroblog.core.model.ServerAddress

/** Never fetch an icon or instance description from a server suggested by an external app. */
@Composable
fun LoginConfirmation(
    link: LoginLink,
    onDismiss: () -> Unit,
    onConfirm: (ServerAddress) -> Unit,
    onSwitch: () -> Unit,
    accounts: SettingsViewModel = hiltViewModel(),
    signIn: SignInStatusViewModel = hiltViewModel(),
) {
    val state by accounts.uiState.collectAsStateWithLifecycle()
    val signingIn by signIn.signingIn.collectAsStateWithLifecycle()
    val known = link.existingAccount(state.accounts)
    val action = if (known != null) R.string.switch_account else R.string.choose_server_sign_in
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.login_review_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr)
                Text(link.address.origin, style = style)
                link.username?.let { Text("@$it", style = style) }
                when {
                    signingIn -> Text(stringResource(R.string.choose_server_signing_in))
                    known != null -> Text(stringResource(R.string.login_review_existing, known.handle))
                    link.username != null -> Text(stringResource(R.string.login_review_hint))
                    else -> Text(stringResource(R.string.login_review_server))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = state.loaded && !signingIn,
                onClick = {
                    if (known == null) {
                        onConfirm(link.address)
                    } else {
                        onSwitch()
                        accounts.switchTo(known)
                    }
                },
            ) { Text(stringResource(action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

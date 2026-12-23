package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** How the shown context reaches a destination that needs an account. */
sealed interface AccountAccess {
    /** The remembered reader and accounts are being read. */
    data object Loading : AccountAccess

    /** An account is shown. */
    data object SignedIn : AccountAccess

    /** A server is read without an account; [signIn] signs in to it, unless a sign-in is under way, [signingIn]. */
    class SignedOut(val signingIn: Boolean, val signIn: () -> Unit) : AccountAccess

    /** No server is chosen and no account signed in to; [chooseServer] opens the server screen. */
    class NoServer(val chooseServer: () -> Unit) : AccountAccess
}

@Composable
fun AccountRequired(title: String, access: AccountAccess, modifier: Modifier = Modifier, onUp: (() -> Unit)? = null) {
    AccessLayout(title, modifier, onUp) {
        when (access) {
            AccountAccess.Loading -> Unit

            AccountAccess.SignedIn -> Unit

            is AccountAccess.SignedOut -> {
                AccessMessage(stringResource(R.string.placeholder_signed_out))
                ProgressButton(stringResource(R.string.placeholder_sign_in), access.signingIn, onClick = access.signIn)
            }

            is AccountAccess.NoServer -> {
                AccessMessage(stringResource(R.string.placeholder_no_server))
                Button(onClick = access.chooseServer) { Text(stringResource(R.string.placeholder_choose_server)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccessLayout(title: String, modifier: Modifier, onUp: (() -> Unit)?, content: @Composable () -> Unit) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { if (onUp != null) NavigateUpButton(onClick = onUp) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).readingColumn()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            content()
        }
    }
}

@Composable
private fun AccessMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

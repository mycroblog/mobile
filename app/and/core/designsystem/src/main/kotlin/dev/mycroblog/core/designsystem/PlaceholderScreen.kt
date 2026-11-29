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

    /** A server is read without an account; [signIn] signs in to it. */
    class SignedOut(val signIn: () -> Unit) : AccountAccess

    /** No server is chosen and no account signed in to; [chooseServer] opens the server screen. */
    class NoServer(val chooseServer: () -> Unit) : AccountAccess
}

/**
 * A destination that needs an account and that this version does not show yet: its title, and a line. For a reader
 * without an account ([access]), the line says it needs one, with the way to sign in, or to choose a server first.
 * With [onUp], its top app bar has an Up button that calls it.
 */
@Composable
fun PlaceholderScreen(
    title: String,
    access: AccountAccess,
    modifier: Modifier = Modifier,
    onUp: (() -> Unit)? = null,
) {
    PlaceholderLayout(title, modifier, onUp) {
        when (access) {
            AccountAccess.Loading -> Unit

            AccountAccess.SignedIn -> PlaceholderMessage(stringResource(R.string.placeholder_not_yet))

            is AccountAccess.SignedOut -> {
                PlaceholderMessage(stringResource(R.string.placeholder_signed_out))
                Button(onClick = access.signIn) { Text(stringResource(R.string.placeholder_sign_in)) }
            }

            is AccountAccess.NoServer -> {
                PlaceholderMessage(stringResource(R.string.placeholder_no_server))
                Button(onClick = access.chooseServer) { Text(stringResource(R.string.placeholder_choose_server)) }
            }
        }
    }
}

/**
 * A destination that needs no account and that this version does not show yet: its title, and a line that says so,
 * whoever reads it. With [onUp], its top app bar has an Up button that calls it.
 */
@Composable
fun PlaceholderScreen(title: String, modifier: Modifier = Modifier, onUp: (() -> Unit)? = null) {
    PlaceholderLayout(title, modifier, onUp) { PlaceholderMessage(stringResource(R.string.placeholder_not_yet)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceholderLayout(
    title: String,
    modifier: Modifier,
    onUp: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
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
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            content()
        }
    }
}

@Composable
private fun PlaceholderMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

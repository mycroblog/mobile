package dev.mycroblog.app.navigation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.mycroblog.app.R
import dev.mycroblog.core.model.SignInFailure
import dev.mycroblog.core.model.SignedInAccount

/** What the root says when a sign-in did not finish; nothing when the user closed the browser themselves. */
@Composable
internal fun signInFailureMessage(failure: SignInFailure): String? = when (failure) {
    SignInFailure.Cancelled -> null

    SignInFailure.Denied -> stringResource(R.string.sign_in_denied)

    SignInFailure.NoBrowser -> stringResource(R.string.sign_in_no_browser)

    SignInFailure.Mismatch -> stringResource(R.string.sign_in_mismatch)

    SignInFailure.NoAnswer -> stringResource(R.string.sign_in_no_answer)

    SignInFailure.NotSaved -> stringResource(R.string.sign_in_not_saved)

    is SignInFailure.AccountUnread -> signInFailureMessage(failure.cause)

    is SignInFailure.Refused -> failure.reason?.let { stringResource(R.string.sign_in_refused_reason, it) }
        ?: stringResource(R.string.sign_in_refused)
}

/** The server accepted the sign-in and only the account is still to be read: trying again needs no browser. */
@Composable
internal fun AccountUnreadDialog(failure: SignInFailure.AccountUnread, onRetry: () -> Unit, onGiveUp: () -> Unit) {
    AlertDialog(
        // Only an answer ends it: the sign-in is held until then.
        onDismissRequest = {},
        title = { Text(stringResource(R.string.sign_in_unread_title, failure.host)) },
        text = { signInFailureMessage(failure.cause)?.let { Text(it) } },
        confirmButton = { TextButton(onClick = onRetry) { Text(stringResource(R.string.sign_in_retry)) } },
        dismissButton = { TextButton(onClick = onGiveUp) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** The sign-in of [account] ended, and its notifications with it (ADR-0007 §4). */
@Composable
internal fun ExpiredDialog(account: SignedInAccount, onSignIn: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.sign_in_expired_title)) },
        text = { Text(stringResource(R.string.sign_in_expired_message, "\u2066${account.handle}\u2069")) },
        confirmButton = { TextButton(onClick = onSignIn) { Text(stringResource(R.string.sign_in_again)) } },
        dismissButton = { TextButton(onClick = onLater) { Text(stringResource(R.string.sign_in_later)) } },
    )
}

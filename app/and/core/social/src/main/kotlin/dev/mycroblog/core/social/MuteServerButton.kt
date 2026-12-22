package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class ServerMuteModel @Inject constructor(val tools: AccountTools) : ViewModel()

/** The server of a remote [account], which a person can mute as a whole. */
private fun serverOf(account: Account) =
    account.handle?.removePrefix("@")?.substringAfter('@', "")?.takeIf { it.isNotBlank() }

@Composable
fun MuteServerButton(context: ReaderContext, author: Account) {
    for (action in muteServerAction(context, author)) TextButton(onClick = action.onClick) { Text(action.label) }
}

/** Mutes the server of [account], after a question that this shows; nothing for an account of the reader's server. */
@Composable
fun muteServerAction(context: ReaderContext, account: Account): List<MenuAction> {
    val host = serverOf(account) ?: return emptyList()
    val model = hiltViewModel<ServerMuteModel>()
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable(host) { mutableStateOf(false) }
    var failure by remember(host) { mutableStateOf<TimelineFailure?>(null) }
    var busy by remember(host) { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            title = { Text(stringResource(R.string.social_mute_domain, host)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.social_mute_server_help))
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    failure?.let { Text(failureMessage(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    failure = null
                    scope.launch {
                        try {
                            model.tools.apply(context, AccountSection.DOMAINS, "", AccountButton.MUTE, host)
                            confirm = false
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            failure = TimelineFailure.Unexpected
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.social_mute_server)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }, enabled = !busy) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
    return listOf(
        MenuAction(stringResource(R.string.social_mute_server), Icons.Outlined.PublicOff, destructive = true) {
            failure = null
            confirm = true
        },
    )
}

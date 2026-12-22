package dev.mycroblog.core.social

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.AccountButton
import dev.mycroblog.core.model.AccountSection
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.ReaderContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class ServerMuteModel @Inject constructor(val tools: AccountTools) : ViewModel()

/** The server of an account of another server, or null for one of the reader's own. */
val Account.server: String?
    get() = handle?.removePrefix("@")?.substringAfter('@', "")?.takeIf { it.isNotBlank() }

@Composable
fun MuteServerButton(context: ReaderContext, author: Account) {
    val host = author.server ?: return
    var confirm by remember(host) { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.social_mute_server)) }
    if (confirm) MuteServerDialog(context, host) { confirm = false }
}

@Composable
fun MuteServerDialog(context: ReaderContext, host: String, close: () -> Unit) {
    val model = hiltViewModel<ServerMuteModel>()
    val scope = rememberCoroutineScope()
    var failed by remember(host) { mutableStateOf(false) }
    var busy by remember(host) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.social_mute_domain, host)) },
        text = { if (failed) Text(stringResource(R.string.social_failed)) },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        model.tools.apply(context, AccountSection.DOMAINS, "", AccountButton.MUTE, host)
                        close()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.social_mute_server)) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

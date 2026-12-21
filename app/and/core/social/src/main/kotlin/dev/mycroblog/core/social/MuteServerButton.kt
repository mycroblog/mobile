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

@Composable
fun MuteServerButton(context: ReaderContext, author: Account) {
    val host = author.handle?.removePrefix("@")?.substringAfter('@', "")?.takeIf { it.isNotBlank() } ?: return
    val model = hiltViewModel<ServerMuteModel>()
    val scope = rememberCoroutineScope()
    var confirm by remember(host) { mutableStateOf(false) }
    var failed by remember(host) { mutableStateOf(false) }
    var busy by remember(host) { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }, enabled = !busy) { Text(stringResource(R.string.social_mute_server)) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.social_mute_domain, host)) },
            text = { if (failed) Text(stringResource(R.string.social_failed)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            model.tools.apply(context, AccountSection.DOMAINS, "", AccountButton.MUTE, host)
                            confirm = false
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
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

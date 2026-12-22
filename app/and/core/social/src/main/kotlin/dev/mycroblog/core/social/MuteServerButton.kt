package dev.mycroblog.core.social

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.AccountToolFailure
import dev.mycroblog.core.model.AccountTools
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineLoad
import javax.inject.Inject

@HiltViewModel
internal class ServerMuteModel @Inject constructor(private val tools: AccountTools, private val writes: Writes) :
    ViewModel() {
    fun mute(context: ReaderContext, host: String) {
        writes.send(context, "server:$host", "mute", {
            try {
                tools.muteDomain(context, host)
                TimelineLoad.Loaded
            } catch (error: AccountToolFailure) {
                TimelineLoad.Failed(error.failure)
            }
        }) { failure -> if (failure != null) writes.tell(context, "server:$host", failure) { mute(context, host) } }
    }
}

/** The server of a remote [account], which a person can mute as a whole. */
private fun serverOf(account: Account) =
    account.handle?.removePrefix("@")?.substringAfter('@', "")?.takeIf { it.isNotBlank() }

/** Mutes the server of [account], after a question that this shows; nothing for an account of the reader's server. */
@Composable
fun muteServerAction(context: ReaderContext, account: Account): List<MenuAction> {
    val host = serverOf(account) ?: return emptyList()
    val model = hiltViewModel<ServerMuteModel>()
    var confirm by rememberSaveable(host) { mutableStateOf(false) }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.social_mute_domain, host),
            message = stringResource(R.string.social_mute_server_help),
            confirm = stringResource(R.string.social_mute_server),
            onConfirm = {
                confirm = false
                model.mute(context, host)
            },
            onDismiss = { confirm = false },
        )
    }
    return listOf(
        MenuAction(stringResource(R.string.social_mute_server), Icons.Outlined.PublicOff, destructive = true) {
            confirm = true
        },
    )
}

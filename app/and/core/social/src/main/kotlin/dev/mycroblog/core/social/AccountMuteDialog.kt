package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction

private val durations = listOf(
    0 to R.string.social_mute_forever,
    3600 to R.string.social_mute_hour,
    86400 to R.string.social_mute_day,
    604800 to R.string.social_mute_week,
    2592000 to R.string.social_mute_month,
)

@Composable
fun AccountMuteDialog(context: ReaderContext, author: Account, model: SocialViewModel, close: () -> Unit) {
    var hide by rememberSaveable(author.id) { mutableStateOf(true) }
    var duration by rememberSaveable(author.id) { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.social_mute_for, author.handle.orEmpty())) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    for ((seconds, label) in durations) {
                        RadioRow(stringResource(label), duration == seconds) { duration = seconds }
                    }
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(hide, role = Role.Switch) { hide = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.social_mute_notifications), Modifier.weight(1f))
                    Switch(hide, null)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !model.writing, onClick = {
                close()
                model.act(
                    context,
                    SocialAction(ActionKind.MUTE, author.id, muteSeconds = duration, hideNotifications = hide),
                )
            }) { Text(stringResource(R.string.social_mute)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

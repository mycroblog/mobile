package dev.mycroblog.feature.messages.impl

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.messages.api.MessagesKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey

fun EntryProviderScope<NavKey>.messagesEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<MessagesKey> { key ->
        val title = stringResource(R.string.messages_title)
        val up = navigateUp(key)
        WithAccount(title, context, access, up) { reader, model ->
            var hiding by rememberSaveable { mutableStateOf<String?>(null) }
            hiding?.let { id ->
                AlertDialog(
                    onDismissRequest = { hiding = null },
                    title = { Text(stringResource(R.string.messages_confirm)) },
                    confirmButton = {
                        TextButton(onClick = {
                            model.conversation(reader, id, hide = true)
                            hiding = null
                        }) { Text(stringResource(R.string.messages_hide)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { hiding = null }) { Text(stringResource(android.R.string.cancel)) }
                    },
                )
            }
            SocialList(
                title,
                reader,
                SocialFeed(SocialKind.MESSAGES),
                model,
                up,
                header = {
                    Button(
                        onClick = {
                            navigate(ComposeKey(reader.origin, checkNotNull(reader.accountId), direct = true))
                        },
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) { Text(stringResource(R.string.messages_new)) }
                },
                message = { message ->
                    Row(Modifier.padding(horizontal = 16.dp)) {
                        Text(
                            message.participants.joinToString(", "),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (message.unread) {
                            Text(
                                stringResource(R.string.messages_unread),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        if (message.unread) {
                            TextButton(
                                onClick = { model.conversation(reader, message.id, hide = false) },
                                enabled = !model.writing,
                            ) { Text(stringResource(R.string.messages_read)) }
                        }
                        TextButton(onClick = { hiding = message.id }, enabled = !model.writing) {
                            Text(stringResource(R.string.messages_hide))
                        }
                    }
                    SocialPost(
                        message.post,
                        open = { id ->
                            model.conversation(reader, message.id, hide = false)
                            navigate(ThreadKey(reader, id))
                        },
                        media = { id, index -> navigate(MediaViewerKey(reader, id, index)) },
                    )
                },
            )
        }
    }
}

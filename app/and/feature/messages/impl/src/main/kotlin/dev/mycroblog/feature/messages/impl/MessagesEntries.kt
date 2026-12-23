package dev.mycroblog.feature.messages.impl

import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.core.social.FeedRows
import dev.mycroblog.core.social.SocialList
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.WithAccount
import dev.mycroblog.feature.messages.api.MessagesKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.ThreadKey

fun EntryProviderScope<NavKey>.messagesEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<MessagesKey> { key ->
        val up = navigateUp(key)
        WithAccount(stringResource(R.string.messages_title), context, access, up) { reader, model ->
            Messages(reader, model, up, navigate)
        }
    }
}

@Composable
private fun Messages(
    reader: ReaderContext,
    model: SocialViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
    messages: MessagesViewModel = hiltViewModel(),
) {
    val account = checkNotNull(reader.accountId)
    val compose = { navigate(ComposeKey(reader.origin, account, direct = true)) }
    val unsent by remember(reader) { messages.unsent(reader) }.collectAsStateWithLifecycle()
    var hiding by rememberSaveable { mutableStateOf<String?>(null) }
    hiding?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.messages_confirm),
            message = stringResource(R.string.messages_confirm_help),
            confirm = stringResource(R.string.messages_hide),
            onConfirm = {
                hiding = null
                model.conversation(reader, id, hide = true)
            },
            onDismiss = { hiding = null },
        )
    }
    DiscardQuestion { messages.discard(reader, it) }
    val label = stringResource(R.string.messages_new)
    SocialList(
        title = stringResource(R.string.messages_title),
        context = reader,
        feed = SocialFeed(SocialKind.MESSAGES),
        model = model,
        up = up,
        empty = EmptyFeed(
            stringResource(R.string.messages_none),
            Icons.Outlined.MailOutline,
            stringResource(R.string.messages_none_help),
        ),
        rows = FeedRows(
            message = { message ->
                ConversationRow(
                    message,
                    account,
                    enabled = !model.sending(reader, message.id),
                    open = {
                        if (message.unread) model.readConversation(reader, message.id, message.post.id)
                        navigate(ThreadKey(reader, message.post.post.id))
                    },
                    markRead = { model.conversation(reader, message.id, hide = false) },
                    hide = { hiding = message.id },
                )
            },
        ),
        floatingActionButton = {
            ExtendedFloatingActionButton(
                modifier = Modifier.besideReading(),
                text = { Text(label) },
                icon = { Icon(Icons.Outlined.Edit, null) },
                onClick = compose,
            )
        },
        header = if (unsent.isEmpty()) {
            null
        } else {
            {
                if (messages.failed) item(key = "unsent-failed") { UnsentFailure() }
                items(unsent, key = { "unsent:${it.id}" }, contentType = { "unsent" }) { post ->
                    UnsentRow(
                        post,
                        edit = {
                            navigate(
                                ComposeKey(
                                    reader.origin,
                                    account,
                                    replyId = post.replyId,
                                    recoveryId = "unsent:${post.id}",
                                ),
                            )
                        },
                        retry = { messages.retry(reader, post.id) },
                    )
                }
            }
        },
    )
}

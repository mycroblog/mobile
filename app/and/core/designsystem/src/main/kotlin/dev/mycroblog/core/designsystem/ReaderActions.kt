package dev.mycroblog.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.Badge
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.PostLink
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.SignedInAccount
import kotlinx.coroutines.flow.Flow

class ReaderActions(
    val account: SignedInAccount?,
    val switchAccount: () -> Unit,
    val compose: (replyId: String?) -> Unit,
    val quote: (PostRecord) -> Unit,
    val profile: (String) -> Unit,
    val hashtag: (String) -> Unit,
    val voice: (String) -> Unit,
    val reselected: Flow<Unit>,
    /** Whether an account that is not shown has unread notifications. Only what shows it reads it. */
    val unreadElsewhere: () -> Boolean = { false },
) {
    fun open(link: PostLink) = when (link) {
        is PostLink.Profile -> profile(link.accountId)
        is PostLink.Hashtag -> hashtag(link.name)
    }
}

val LocalReaderActions = staticCompositionLocalOf<ReaderActions?> { null }

/** Whether this device is in a voice chat, whose sound other sound must not stop. */
val LocalInCall = staticCompositionLocalOf { false }

@Composable
fun OnTabReselected(onReselect: suspend () -> Unit) {
    val requests = LocalReaderActions.current?.reselected ?: return
    val current by rememberUpdatedState(onReselect)
    LaunchedEffect(requests) { requests.collect { current() } }
}

@Composable
fun rememberTabListState(): LazyListState {
    val list = rememberLazyListState()
    OnTabReselected { list.requestScrollToItem(0) }
    return list
}

@Composable
fun ComposeButton(reply: Boolean = false, onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        modifier = Modifier.besideReading(),
        onClick = onClick,
        icon = { Icon(if (reply) Icons.AutoMirrored.Filled.Reply else Icons.Filled.Edit, null) },
        text = { Text(stringResource(if (reply) R.string.reader_reply else R.string.reader_new_post)) },
    )
}

@Composable
fun ReaderControls() {
    val actions = LocalReaderActions.current ?: return
    val account = actions.account
    val unreadElsewhere = actions.unreadElsewhere()
    val label = listOfNotNull(
        stringResource(R.string.reader_switch_account),
        account?.handle,
        if (unreadElsewhere) stringResource(R.string.reader_unread_elsewhere) else null,
    ).joinToString()
    IconButton(onClick = actions.switchAccount, modifier = Modifier.testTag("switch-account")) {
        val avatar = account?.avatar
        Box {
            if (avatar.isNullOrBlank()) {
                Icon(Icons.Outlined.AccountCircle, label)
            } else {
                MotionImage(
                    model = avatar,
                    contentDescription = label,
                    modifier = Modifier.size(32.dp).clip(CircleShape),
                    contentScale = ContentScale.Crop,
                    error = androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.Outlined.AccountCircle),
                )
            }
            // No number: it would read as the count of the account that is shown. The ring sets it off from a picture.
            if (unreadElsewhere) {
                Badge(
                    Modifier.align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(1.5.dp)
                        .testTag("unread-elsewhere"),
                )
            }
        }
    }
}

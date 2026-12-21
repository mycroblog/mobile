package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.SignedInAccount
import kotlinx.coroutines.flow.Flow

class ReaderActions(
    val account: SignedInAccount?,
    val switchAccount: () -> Unit,
    val appSettings: () -> Unit,
    val compose: (replyId: String?) -> Unit,
    val quote: (PostRecord) -> Unit,
    val profile: (String) -> Unit,
    val reselected: Flow<Unit>,
)

val LocalReaderActions = staticCompositionLocalOf<ReaderActions?> { null }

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
        onClick = onClick,
        icon = { Icon(if (reply) Icons.AutoMirrored.Filled.Reply else Icons.Filled.Edit, null) },
        text = { Text(stringResource(if (reply) R.string.reader_reply else R.string.reader_new_post)) },
    )
}

@Composable
fun ReaderControls() {
    val actions = LocalReaderActions.current ?: return
    Row {
        AccountSwitcherButton(actions)
        IconButton(onClick = actions.appSettings, modifier = Modifier.testTag("app-settings")) {
            Icon(Icons.Outlined.Settings, stringResource(R.string.reader_app_settings))
        }
    }
}

@Composable
private fun AccountSwitcherButton(actions: ReaderActions) {
    val account = actions.account
    val label = stringResource(R.string.reader_switch_account) + account?.let { ", " + it.handle }.orEmpty()
    IconButton(onClick = actions.switchAccount, modifier = Modifier.testTag("switch-account")) {
        val avatar = account?.avatar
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
    }
}

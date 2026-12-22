package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialRelation

private fun List<PendingAction>.follow(id: String) = lastOrNull {
    it.action.id == id && (it.action.kind == ActionKind.FOLLOW || it.action.kind == ActionKind.UNFOLLOW)
}

/**
 * Follows [account] or ends it. A tap shows its result at once (ADR-0008 §6) and the button waits while the change is
 * queued; put [FollowFailure] near it for the reason of a rejected one. The [main] action of a screen is filled.
 */
@Composable
fun FollowButton(
    context: ReaderContext,
    account: Account,
    relation: SocialRelation,
    model: SocialViewModel,
    modifier: Modifier = Modifier,
    main: Boolean = false,
    locked: Boolean = false,
    allowed: Boolean = true,
) {
    val pending by model.pending(context).collectAsStateWithLifecycle()
    val change = pending.follow(account.id)?.takeUnless { it.failed }
    val following = change?.let { it.action.kind == ActionKind.FOLLOW } ?: (relation.following || relation.requested)
    // The server tells whether a queued follow became one or a request.
    val requested = following && if (change == null) relation.requested else locked && !relation.following
    var asking by rememberSaveable(account.id) { mutableStateOf(false) }
    fun send(kind: ActionKind) = model.act(context, SocialAction(kind, account.id))
    if (asking) {
        ConfirmDialog(
            title = stringResource(R.string.follow_stop, account.handle.orEmpty()),
            confirm = stringResource(R.string.follow_unfollow),
            onConfirm = {
                asking = false
                send(ActionKind.UNFOLLOW)
            },
            onDismiss = { asking = false },
        )
    }
    val enabled = change == null && (following || allowed)
    if (following) {
        OutlinedButton(
            onClick = { if (relation.requested) send(ActionKind.UNFOLLOW) else asking = true },
            modifier = modifier,
            enabled = enabled,
        ) { Text(stringResource(if (requested) R.string.follow_requested else R.string.follow_following)) }
        return
    }
    val label = stringResource(
        when {
            locked -> R.string.follow_request
            relation.followedBy -> R.string.follow_back
            else -> R.string.follow_follow
        },
    )
    if (main) {
        Button(onClick = { send(ActionKind.FOLLOW) }, modifier = modifier, enabled = enabled) { Text(label) }
    } else {
        FilledTonalButton(onClick = { send(ActionKind.FOLLOW) }, modifier = modifier, enabled = enabled) {
            Text(label)
        }
    }
}

/** Why following or unfollowing [accountId] did not work, with the ways out of it. */
@Composable
fun FollowFailure(context: ReaderContext, accountId: String, model: SocialViewModel, modifier: Modifier = Modifier) {
    val pending by model.pending(context).collectAsStateWithLifecycle()
    val change = pending.follow(accountId)?.takeIf { it.failed } ?: return
    Column(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        val label = if (change.action.kind == ActionKind.FOLLOW) {
            R.string.follow_failed
        } else {
            R.string.follow_unfollow_failed
        }
        Text(
            change.reason ?: stringResource(label),
            Modifier.padding(top = 8.dp),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row {
            TextButton(onClick = {
                model.resolve(context, change.id, retry = true)
            }, enabled = !model.sending(context, change.id)) {
                Text(stringResource(R.string.social_retry))
            }
            TextButton(onClick = {
                model.resolve(context, change.id, retry = false)
            }, enabled = !model.sending(context, change.id)) {
                Text(stringResource(R.string.follow_discard))
            }
        }
    }
}

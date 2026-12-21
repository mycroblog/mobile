package dev.mycroblog.core.social

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.post.ReactionChips
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction

@Composable
fun InlineActions(
    context: ReaderContext?,
    post: PostRecord,
    onQuote: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    if (context?.accountId == null) {
        ReactionChips(post)
        return
    }
    val model = hiltViewModel<SocialViewModel>()
    var picking by remember(context, post.id) { mutableStateOf(false) }
    val queue by model.pending(context).collectAsStateWithLifecycle()
    val pending = queue.firstOrNull {
        it.action.id == post.id && !it.failed &&
            (it.action.kind == ActionKind.FAVOURITE || it.action.kind == ActionKind.UNFAVOURITE)
    }
    val favourite = pending?.let { it.action.kind == ActionKind.FAVOURITE } ?: post.favourited
    fun send(action: SocialAction) = model.act(context, action)
    ReactionChips(post, !model.writing && pending == null, ::send)
    FlowRow {
        @Composable
        fun button(icon: ImageVector, label: Int, selected: Boolean = false, onClick: () -> Unit) {
            IconButton(onClick, enabled = !model.writing) {
                Icon(
                    icon,
                    stringResource(label),
                    tint = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        if (onReply != null &&
            post.allowsReply
        ) {
            button(Icons.AutoMirrored.Outlined.Reply, R.string.inline_reply, onClick = onReply)
        }
        IconButton(
            onClick = { picking = true },
            enabled = !model.writing && pending == null,
            modifier = Modifier.testTag("react-${post.id}"),
        ) {
            Icon(Icons.Outlined.AddReaction, stringResource(R.string.inline_react))
        }
        if (onQuote != null && post.canQuote(context.accountId)) {
            button(Icons.Outlined.FormatQuote, R.string.inline_quote, onClick = onQuote)
        }
        if (!compact) {
            if (favourite) {
                button(Icons.Filled.Star, R.string.inline_unfavourite, true) {
                    send(SocialAction(ActionKind.UNFAVOURITE, post.id))
                }
            } else {
                button(Icons.Outlined.StarBorder, R.string.inline_favourite) {
                    send(SocialAction(ActionKind.FAVOURITE, post.id))
                }
            }
            val boosted = post.boosted || post.pendingBoost
            if (boosted || post.canBoost(context.accountId)) {
                button(
                    Icons.Outlined.Repeat,
                    if (boosted) R.string.inline_unboost else R.string.inline_boost,
                    boosted,
                ) {
                    send(SocialAction(if (boosted) ActionKind.UNBOOST else ActionKind.BOOST, post.id))
                }
            }
            if (post.eventId == null) {
                button(
                    if (post.bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    if (post.bookmarked) R.string.inline_unbookmark else R.string.inline_bookmark,
                    post.bookmarked,
                ) {
                    send(SocialAction(if (post.bookmarked) ActionKind.UNBOOKMARK else ActionKind.BOOKMARK, post.id))
                }
            }
        }
    }
    if (!compact && model.lastTarget == (context to post.id)) SocialError(model.writeFailure)
    if (picking) {
        EmojiDialog(context, { picking = false }) { code ->
            send(
                if (code.trim(':') == post.reaction) {
                    SocialAction(ActionKind.UNREACT, post.id)
                } else {
                    SocialAction(ActionKind.REACT, post.id, code)
                },
            )
        }
    }
}

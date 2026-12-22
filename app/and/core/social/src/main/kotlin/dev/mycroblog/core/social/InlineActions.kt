package dev.mycroblog.core.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.post.ReactionChips
import dev.mycroblog.core.designsystem.post.compactCount
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction

/**
 * What a signed-in reader does with a post, with how often others did it. The screen adds what else it offers in
 * [trailing].
 */
@Composable
fun InlineActions(
    context: ReaderContext?,
    post: PostRecord,
    onQuote: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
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
    FlowRow(verticalArrangement = Arrangement.Center) {
        val resources = LocalResources.current

        @Composable
        fun button(
            icon: ImageVector,
            label: Int,
            selected: Boolean = false,
            count: Int = 0,
            unit: Int? = null,
            enabled: Boolean = true,
            onClick: () -> Unit,
        ) {
            val color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            val name = stringResource(label)
            val description = if (unit == null || count == 0) {
                name
            } else {
                name + ", " + resources.getQuantityString(unit, count, count)
            }
            TextButton(
                onClick,
                enabled = enabled && !model.writing,
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = description },
            ) {
                Icon(icon, null, tint = color)
                if (count > 0) {
                    Text(
                        compactCount(count),
                        Modifier.padding(start = 4.dp).clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelMedium,
                        color = color,
                    )
                }
            }
        }
        val counts = post.counts
        if (onReply != null && post.allowsReply) {
            button(
                Icons.AutoMirrored.Outlined.Reply,
                R.string.inline_reply,
                count = counts.replies,
                unit = DesignR.plurals.post_replies,
                onClick = onReply,
            )
        }
        val boosted = post.boosted || post.pendingBoost
        if (boosted || post.canBoost(context.accountId)) {
            button(
                Icons.Outlined.Repeat,
                if (boosted) R.string.inline_unboost else R.string.inline_boost,
                boosted,
                counts.boosts,
                DesignR.plurals.post_boosts,
            ) { send(SocialAction(if (boosted) ActionKind.UNBOOST else ActionKind.BOOST, post.id)) }
        }
        button(
            if (favourite) Icons.Filled.Star else Icons.Outlined.StarBorder,
            if (favourite) R.string.inline_unfavourite else R.string.inline_favourite,
            favourite,
            counts.favourites,
            DesignR.plurals.post_favourites,
        ) { send(SocialAction(if (favourite) ActionKind.UNFAVOURITE else ActionKind.FAVOURITE, post.id)) }
        IconButton(
            onClick = { picking = true },
            enabled = !model.writing && pending == null,
            modifier = Modifier.testTag("react-${post.id}"),
        ) {
            Icon(
                Icons.Outlined.AddReaction,
                stringResource(R.string.inline_react),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onQuote != null && post.canQuote(context.accountId)) {
            button(Icons.Outlined.FormatQuote, R.string.inline_quote, onClick = onQuote)
        }
        if (post.eventId == null) {
            button(
                if (post.bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                if (post.bookmarked) R.string.inline_unbookmark else R.string.inline_bookmark,
                post.bookmarked,
            ) { send(SocialAction(if (post.bookmarked) ActionKind.UNBOOKMARK else ActionKind.BOOKMARK, post.id)) }
        }
        trailing?.invoke()
    }
    if (model.lastTarget == (context to post.id)) SocialError(model.writeFailure)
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

package dev.mycroblog.core.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.post.PostMark
import dev.mycroblog.core.designsystem.post.PostSwipe
import dev.mycroblog.core.designsystem.post.ReactionChips
import dev.mycroblog.core.designsystem.post.RowAction
import dev.mycroblog.core.designsystem.post.compactCount
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction

/**
 * What a signed-in reader does with a post, with how often others did it, by its weight: a reply, passing it on, then
 * the lighter answers. Quoting and saving are in the menu, with what else [menu] adds to them. An action
 * that the post does not allow, or not yet, keeps its place, dimmed, so that each one stays where the reader expects it.
 *
 * A [compact] post (#246) has only its reactions here: its row offers the actions of [postSwipe].
 */
@Composable
fun InlineActions(
    context: ReaderContext?,
    post: PostRecord,
    onQuote: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    menu: MenuGroups? = null,
    compact: Boolean = false,
) {
    if (context?.accountId == null) {
        ReactionChips(post)
        return
    }
    Actions(context, post, hiltViewModel(), onQuote, onReply, { PostOverflow(it, menu) }, compact)
}

@Composable
internal fun Actions(
    context: ReaderContext,
    post: PostRecord,
    model: SocialViewModel,
    onQuote: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    menu: @Composable (List<MenuAction>) -> Unit = { PostOverflow(it) },
    compact: Boolean = false,
) {
    val offers = offers(context, post, model, onQuote, onReply)
    ReactionChips(post, offers.steady, offers.send)
    if (compact) return
    val counts = post.counts
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PlacedAction(offers.reply, count = counts.replies, unit = DesignR.plurals.post_replies)
        PlacedAction(offers.boost, count = counts.boosts, unit = DesignR.plurals.post_boosts)
        PlacedAction(offers.favourite, count = counts.favourites, unit = DesignR.plurals.post_favourites)
        PlacedAction(offers.react, Modifier.testTag("react-${post.id}"))
        menu(offers.saving)
    }
}

/**
 * The actions of [post] for a compact row (#246) of a signed-in reader: what a swipe reveals on each side, the menu of
 * the row of actions, and the marks of what the reader did. Each action is the one that the row of actions offers.
 */
@Composable
fun postSwipe(
    context: ReaderContext,
    post: PostRecord,
    onQuote: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    model: SocialViewModel = hiltViewModel(),
    menu: MenuGroups? = null,
): PostSwipe {
    val offers = offers(context, post, model, onQuote, onReply)
    val app = LocalContext.current
    val link = webLink(post.url)
    val share =
        RowAction("share", stringResource(R.string.social_share), Icons.Outlined.Share, allowed = link != null) {
            link?.let(app::shareLink)
        }
    return PostSwipe(
        trailing = listOf(offers.reply, offers.boost, offers.favourite, offers.react),
        leading = listOf(offers.quote, offers.bookmark, share),
        hasMenu = menu != null || offers.saving.isNotEmpty(),
        menu = { menu?.invoke(offers.saving) ?: listOf(offers.saving) },
        marks = listOfNotNull(
            PostMark.BOOSTED.takeIf { offers.boost.active },
            PostMark.FAVOURITED.takeIf { offers.favourite.active },
            PostMark.BOOKMARKED.takeIf { offers.bookmark.active },
            PostMark.REACTED.takeIf { offers.react.active },
        ),
    )
}

/**
 * What a signed-in reader can do with a post now, once for the row of actions and for the swipe of a compact row.
 * While the post is not [steady], a change of it is on its way and its reactions wait.
 */
private class Offers(
    val steady: Boolean,
    val send: (SocialAction) -> Unit,
    val reply: RowAction,
    val boost: RowAction,
    val favourite: RowAction,
    val react: RowAction,
    val quote: RowAction,
    val bookmark: RowAction,
) {
    /** Quoting and saving as the menu offers them: it leaves out what the post does not allow. */
    val saving: List<MenuAction>
        get() = listOf(quote, bookmark).filter { it.allowed }
            .map { MenuAction(it.label, it.icon, onClick = it.onClick) }
}

@Composable
private fun offers(
    context: ReaderContext,
    post: PostRecord,
    model: SocialViewModel,
    onQuote: (() -> Unit)?,
    onReply: (() -> Unit)?,
): Offers {
    val pending by pendingAction(context, model, post.id) { queue ->
        queue.firstOrNull {
            it.action.id == post.id && !it.failed &&
                (it.action.kind == ActionKind.FAVOURITE || it.action.kind == ActionKind.UNFAVOURITE)
        }
    }
    val favourite = pending?.let { it.action.kind == ActionKind.FAVOURITE } ?: post.favourited
    val send: (SocialAction) -> Unit = { model.act(context, it) }
    val dialogs = rowDialogs()
    // Another change of this post waits for the one on its way. Those of other posts do not.
    val ready by remember(context, model, post.id) { derivedStateOf { !model.sending(context, post.id) } }
    val boosted = post.boosted || post.pendingBoost
    val saved = post.bookmarked
    return Offers(
        steady = ready && pending == null,
        send = send,
        reply = RowAction(
            "reply",
            stringResource(R.string.inline_reply),
            Icons.AutoMirrored.Outlined.Reply,
            allowed = onReply != null && post.allowsReply,
        ) { onReply?.invoke() },
        boost = RowAction(
            "boost",
            stringResource(if (boosted) R.string.inline_unboost else R.string.inline_boost),
            Icons.Outlined.Repeat,
            active = boosted,
            allowed = ready && (boosted || post.canBoost(context.accountId)),
        ) { send(SocialAction(if (boosted) ActionKind.UNBOOST else ActionKind.BOOST, post.id)) },
        favourite = RowAction(
            "favourite",
            stringResource(if (favourite) R.string.inline_unfavourite else R.string.inline_favourite),
            if (favourite) Icons.Filled.Star else Icons.Outlined.StarBorder,
            active = favourite,
        ) { send(SocialAction(if (favourite) ActionKind.UNFAVOURITE else ActionKind.FAVOURITE, post.id)) },
        react = RowAction(
            "react",
            stringResource(R.string.inline_react),
            Icons.Outlined.AddReaction,
            active = post.reaction != null,
            allowed = ready && pending == null,
        ) { dialogs.open(ReactionPicker, Reacting(context, post.id, post.reaction)) },
        quote = RowAction(
            "quote",
            stringResource(R.string.inline_quote),
            Icons.Outlined.FormatQuote,
            allowed = onQuote != null && post.canQuote(context.accountId),
        ) { onQuote?.invoke() },
        bookmark = RowAction(
            "bookmark",
            stringResource(if (saved) R.string.inline_unbookmark else R.string.inline_bookmark),
            if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
            active = saved,
            allowed = post.eventId == null,
        ) { send(SocialAction(if (saved) ActionKind.UNBOOKMARK else ActionKind.BOOKMARK, post.id)) },
    )
}

/** The change on its way that [find] picks for [target]. Those of others do not draw its reader again. */
@Composable
fun pendingAction(
    context: ReaderContext,
    model: SocialViewModel,
    target: String,
    find: (List<PendingAction>) -> PendingAction?,
): State<PendingAction?> {
    val queue = model.pending(context).collectAsStateWithLifecycle()
    return remember(queue, target) { derivedStateOf { find(queue.value) } }
}

/** The menu at the end of a post's actions, with a button of their size: [saving], and what [menu] adds to it. */
@Composable
private fun PostOverflow(saving: List<MenuAction>, menu: MenuGroups? = null) {
    if (menu == null && saving.isEmpty()) return
    val label = stringResource(DesignR.string.menu_more)
    OverflowMenu({ menu?.invoke(saving) ?: listOf(saving) }, label = label, button = { open ->
        PostAction(Icons.Filled.MoreHoriz, label, Modifier.offset(x = TARGET_MARGIN), onClick = open)
    })
}

/** An [action] of the row with its [count] in the row's [unit]. */
@Composable
private fun RowScope.PlacedAction(action: RowAction, modifier: Modifier = Modifier, count: Int = 0, unit: Int? = null) =
    PlacedAction(action.icon, action.label, modifier, action.active, count, unit, action.allowed, action.onClick)

/** An action at the start of its share of the row, which keeps the place of the next one. Only the action reacts. */
@Composable
internal fun RowScope.PlacedAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    count: Int = 0,
    unit: Int? = null,
    allowed: Boolean = true,
    onClick: () -> Unit,
) = Box(Modifier.weight(1f)) {
    PostAction(icon, label, modifier.offset(x = -TARGET_MARGIN), active, count, unit, allowed, onClick)
}

/**
 * A small icon with its count, and the same margin on both sides that a press shows on. It is smaller than the 48 dp of
 * a touch target: Compose extends the target of a clickable element evenly into the free room around it, so nothing
 * larger may be drawn around it.
 */
@Composable
private fun PostAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    count: Int = 0,
    unit: Int? = null,
    allowed: Boolean = true,
    onClick: () -> Unit,
) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val description = if (unit == null || count == 0) {
        label
    } else {
        label + ", " + LocalResources.current.getQuantityString(unit, count, count)
    }
    Row(
        modifier.clip(CircleShape)
            .clickable(enabled = allowed, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 32.dp)
            .padding(horizontal = TARGET_MARGIN)
            .alpha(if (allowed) 1f else DIMMED),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
        if (count > 0) {
            Text(
                compactCount(count),
                Modifier.padding(start = 4.dp).clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium,
                color = color,
                maxLines = 1,
            )
        }
    }
}

private const val DIMMED = 0.38f

/** From the edge of an action to its icon, which stays in line with the text of the post. */
private val TARGET_MARGIN = 7.dp

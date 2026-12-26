package dev.mycroblog.feature.timeline.impl

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.R as DesignR
import dev.mycroblog.core.designsystem.RowDialog
import dev.mycroblog.core.designsystem.rowDialogKind
import dev.mycroblog.core.designsystem.rowDialogs
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.PostDetail
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostVisibility
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.social.AccountMuteDialog
import dev.mycroblog.core.social.LocalPostMenu
import dev.mycroblog.core.social.PostMenu
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.muteServerAction
import dev.mycroblog.core.social.reportAction
import dev.mycroblog.feature.events.api.EventBoardKey
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.timeline.api.ComposeKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import kotlinx.serialization.Serializable

/** Where the menu of a post leads the [reader]. */
internal class PostRoutes(private val reader: ReaderContext, private val navigate: (NavKey) -> Unit) {
    fun profile(id: String) = navigate(AccountProfileKey(id))
    fun board(event: String) = navigate(EventBoardKey(event))
    fun open(id: String) = navigate(ThreadKey(reader, id))
    fun edit(id: String) {
        reader.accountId?.let { navigate(ComposeKey(reader.origin, it, editPostId = id)) }
    }
    fun compose(key: ComposeKey) = navigate(key)
}

/** A dialog that the menu opened. */
@Serializable
private enum class PostDialog { POLICY, REDRAFT, DELETE, MUTE, BLOCK }

/** The post as it was when the menu opened something about it, which stays also when the post leaves its list. */
@Serializable
private data class Asking(val context: ReaderContext, val item: TimelinePost, val dialog: PostDialog)

@Serializable
private data class Reading(val context: ReaderContext, val item: TimelinePost, val detail: PostDetail)

/** The state of a screen has no room for an article, and nothing that the menu opens shows the content of the post. */
private fun TimelinePost.outline() = copy(
    post = post.copy(
        contentWarning = null,
        content = emptyList(),
        media = emptyList(),
        article = null,
        quote = null,
        card = null,
    ),
)

private val PostQuestion = rowDialogKind<Asking>("post")
private val PostSheet = rowDialogKind<Reading>("post detail")

/** Gives every post of the screen [content] its menu, and shows over the screen what the menu opens. */
@Composable
fun PostMenus(navigate: (NavKey) -> Unit, content: @Composable () -> Unit) {
    val lead by rememberUpdatedState(navigate)
    val menu = remember {
        PostMenu { context, item, saving -> menuGroups(context, item, PostRoutes(context) { lead(it) }, saving) }
    }
    RowDialog(PostQuestion) { about, close ->
        val routes = PostRoutes(about.context) { lead(it) }
        PostDialogs(about.context, about.item, about.dialog, hiltViewModel(), routes, close)
    }
    RowDialog(PostSheet) { about, close ->
        val routes = PostRoutes(about.context) { lead(it) }
        DetailSheet(about.context, hiltViewModel(), about.item, about.detail, routes, close)
    }
    CompositionLocalProvider(LocalPostMenu provides menu, content = content)
}

/** What an editor of this app can send back without losing a part of the post. */
internal val PostRecord.editable: Boolean get() = article != null || (poll == null && omittedMediaCount == 0)

/** Everything about a post that is not in its row of icons, after the actions [saving] or quoting it. */
@Composable
private fun menuGroups(
    context: ReaderContext,
    item: TimelinePost,
    routes: PostRoutes,
    saving: List<MenuAction>,
    model: SocialViewModel = hiltViewModel(),
): List<List<MenuAction>> {
    val post = item.post
    val own = post.accountId == context.accountId
    val dialogs = rowDialogs()
    val ask = { kind: PostDialog -> dialogs.open(PostQuestion, Asking(context, item.outline(), kind)) }
    fun act(kind: ActionKind) = model.act(context, SocialAction(kind, post.id))
    val profile = MenuAction(stringResource(DesignR.string.post_open_profile), Icons.Outlined.Person) {
        routes.profile(post.accountId)
    }
    return listOf(
        saving + profile,
        post.url?.let { linkActions(it) }.orEmpty(),
        aboutActions(post, own, routes, {
            dialogs.open(PostSheet, Reading(context, item.outline(), it))
        }) { act(ActionKind.UNREACT) },
        if (own) ownActions(post, routes, ::act, ask) else otherActions(post, ::act),
        if (own) deleteActions(post, ask) else authorActions(context, item, ask),
    )
}

@Composable
private fun linkActions(url: String): List<MenuAction> {
    val context = LocalContext.current
    val uri = url.toUri()
    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty() || uri.userInfo != null) return emptyList()
    return listOf(
        MenuAction(stringResource(R.string.action_share), Icons.Outlined.Share) { context.shareLink(url) },
        MenuAction(stringResource(R.string.action_copy_link), Icons.Outlined.ContentCopy) {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, url))
        },
        MenuAction(stringResource(R.string.action_open_link), Icons.AutoMirrored.Outlined.OpenInNew) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.action_no_browser, Toast.LENGTH_SHORT).show()
            }
        },
    )
}

private fun Context.shareLink(url: String) {
    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    startActivity(Intent.createChooser(share, null))
}

@Composable
private fun aboutActions(
    post: PostRecord,
    own: Boolean,
    routes: PostRoutes,
    detail: (PostDetail) -> Unit,
    unreact: () -> Unit,
): List<MenuAction> = buildList {
    val quoted = post.quotedPostId
    if (quoted != null && post.quote == null) {
        // The preview of a hidden quote is left out, and says why.
        val label = when (post.quoteState) {
            "muted_account" -> R.string.post_quoted_muted
            "blocked_account" -> R.string.post_quoted_blocked
            "blocked_domain" -> R.string.post_quoted_domain
            else -> R.string.post_quoted
        }
        add(MenuAction(stringResource(label), Icons.Outlined.FormatQuote) { routes.open(quoted) })
    }
    post.eventId?.let { event ->
        add(MenuAction(stringResource(R.string.action_board), Icons.Outlined.Event) { routes.board(event) })
    }
    add(
        MenuAction(stringResource(R.string.post_translate), Icons.Outlined.Translate) {
            detail(PostDetail.TRANSLATION)
        },
    )
    if (post.edited) {
        add(MenuAction(stringResource(R.string.post_history), Icons.Outlined.History) { detail(PostDetail.HISTORY) })
    }
    add(
        MenuAction(stringResource(R.string.post_reactions), Icons.Outlined.AddReaction) {
            detail(PostDetail.REACTIONS)
        },
    )
    post.reaction?.let { reaction ->
        add(MenuAction(stringResource(R.string.post_unreact, reaction), onClick = unreact))
    }
    if (own && post.eventId == null) {
        add(MenuAction(stringResource(R.string.post_quotes), Icons.Outlined.FormatQuote) { detail(PostDetail.QUOTES) })
    }
}

@Composable
private fun muteThread(post: PostRecord, act: (ActionKind) -> Unit): MenuAction = if (post.threadMuted) {
    MenuAction(stringResource(R.string.post_unmute), Icons.AutoMirrored.Outlined.VolumeUp) {
        act(ActionKind.UNMUTE_THREAD)
    }
} else {
    MenuAction(stringResource(R.string.post_mute), Icons.AutoMirrored.Outlined.VolumeOff) {
        act(ActionKind.MUTE_THREAD)
    }
}

@Composable
private fun otherActions(post: PostRecord, act: (ActionKind) -> Unit) = listOf(muteThread(post, act))

@Composable
private fun ownActions(
    post: PostRecord,
    routes: PostRoutes,
    act: (ActionKind) -> Unit,
    ask: (PostDialog) -> Unit,
): List<MenuAction> = buildList {
    if (post.editable) {
        val label = if (post.article == null) R.string.action_edit else R.string.drafts_edit_article
        add(MenuAction(stringResource(label), Icons.Outlined.Edit) { routes.edit(post.id) })
    }
    if (post.eventId == null) {
        if (post.pinned) {
            add(MenuAction(stringResource(R.string.post_unpin), Icons.Outlined.PushPin) { act(ActionKind.UNPIN) })
        } else if (post.visibility != PostVisibility.DIRECT) {
            add(MenuAction(stringResource(R.string.post_pin), Icons.Outlined.PushPin) { act(ActionKind.PIN) })
        }
        if (post.rules.isNotEmpty()) {
            add(MenuAction(stringResource(R.string.post_policy), Icons.Outlined.Tune) { ask(PostDialog.POLICY) })
        }
    }
    add(muteThread(post, act))
}

@Composable
private fun deleteActions(post: PostRecord, ask: (PostDialog) -> Unit): List<MenuAction> = listOfNotNull(
    MenuAction(stringResource(R.string.compose_redraft), Icons.Outlined.EditNote, destructive = true) {
        ask(PostDialog.REDRAFT)
    }.takeIf { post.eventId == null && post.article == null && post.omittedMediaCount == 0 },
    MenuAction(stringResource(R.string.action_delete), Icons.Outlined.Delete, destructive = true) {
        ask(PostDialog.DELETE)
    },
)

@Composable
private fun authorActions(context: ReaderContext, item: TimelinePost, ask: (PostDialog) -> Unit): List<MenuAction> =
    buildList {
        add(MenuAction(stringResource(R.string.action_mute_author), Icons.Outlined.PersonOff) { ask(PostDialog.MUTE) })
        addAll(muteServerAction(context, item.author))
        add(
            MenuAction(stringResource(R.string.action_block_author), Icons.Outlined.Block, destructive = true) {
                ask(PostDialog.BLOCK)
            },
        )
        addAll(reportAction(context, ReportTarget.Person(item.author, item)))
    }

@Composable
private fun PostDialogs(
    context: ReaderContext,
    item: TimelinePost,
    dialog: PostDialog,
    model: SocialViewModel,
    routes: PostRoutes,
    close: () -> Unit,
) {
    val post = item.post
    when (dialog) {
        PostDialog.POLICY -> PolicyDialog(post, close) { kind, rule ->
            close()
            model.act(context, SocialAction(ActionKind.POLICY, post.id, kind, rule = rule))
        }

        PostDialog.REDRAFT -> RedraftDialog(context, post.id, routes::compose, close)

        PostDialog.DELETE -> ConfirmDialog(
            title = stringResource(R.string.action_delete_question),
            confirm = stringResource(R.string.action_delete),
            destructive = true,
            onConfirm = {
                close()
                model.act(context, SocialAction(ActionKind.DELETE, post.id, accountId = item.author.id))
            },
            onDismiss = close,
        )

        PostDialog.MUTE -> AccountMuteDialog(context, item.author, model, close)

        PostDialog.BLOCK -> ConfirmDialog(
            title = stringResource(R.string.action_block_question),
            confirm = stringResource(R.string.action_block_author),
            destructive = true,
            onConfirm = {
                close()
                model.act(context, SocialAction(ActionKind.BLOCK, item.author.id))
            },
            onDismiss = close,
        )
    }
}

package dev.mycroblog.feature.profile.impl

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialProfile
import dev.mycroblog.core.model.SocialRelation
import dev.mycroblog.core.social.AccountMuteDialog
import dev.mycroblog.core.social.FormWrite
import dev.mycroblog.core.social.SocialViewModel
import dev.mycroblog.core.social.linkActions
import dev.mycroblog.core.social.muteServerAction
import dev.mycroblog.core.social.reportAction
import dev.mycroblog.feature.profile.api.ProfileFeedKey

/** The secondary actions of a profile, and the one its header offers, which edits the reader's own side of it. */
internal class ProfileActions(private val groups: Array<List<MenuAction>>, val edit: () -> Unit) {
    @Composable
    fun Menu() = OverflowMenu(*groups)
}

private enum class Open { EDIT, NOTE, LISTS, MUTE, BLOCK, REMOVE_FOLLOWER }

/** Shows what the actions open: forms, dialogs and questions. */
@Composable
internal fun profileActions(
    reader: ReaderContext,
    profile: SocialProfile,
    model: SocialViewModel,
    navigate: (NavKey) -> Unit,
): ProfileActions {
    val account = profile.account
    val id = account.id
    val feed = SocialFeed(SocialKind.ACCOUNT, id)
    val relation = profile.relation
    val own = id == reader.accountId
    var open by rememberSaveable(id) { mutableStateOf<Open?>(null) }
    val close = { open = null }
    val enabled = !model.sending(reader, id)
    fun manage(action: CommunityAction) = model.manage(reader, feed, action)
    when (open) {
        Open.EDIT -> if (profile.editor != null) EditProfile(profile, reader, model, close)

        Open.NOTE -> if (relation != null) NoteEditor(reader, id, relation, model, close)

        Open.LISTS -> ProfileLists(reader, id, model, close)

        Open.MUTE -> AccountMuteDialog(reader, account, model, close)

        Open.BLOCK -> ConfirmDialog(
            title = stringResource(R.string.profile_confirm, account.handle.orEmpty()),
            message = stringResource(R.string.profile_block_help),
            confirm = stringResource(R.string.profile_block),
            destructive = true,
            onConfirm = {
                close()
                model.act(reader, SocialAction(ActionKind.BLOCK, id))
            },
            onDismiss = close,
        )

        Open.REMOVE_FOLLOWER -> ConfirmDialog(
            title = stringResource(R.string.community_remove_confirm),
            confirm = stringResource(R.string.community_remove),
            destructive = true,
            onConfirm = {
                close()
                manage(CommunityAction.RemoveFollower(id))
            },
            onDismiss = close,
        )

        null -> Unit
    }
    val general = buildList {
        add(
            MenuAction(stringResource(R.string.community_featured), Icons.Outlined.Tag) {
                navigate(ProfileFeedKey(SocialKind.FEATURED_TAGS, id))
            },
        )
        if (own || relation == null) return@buildList
        if (relation.following) {
            add(
                MenuAction(stringResource(R.string.profile_lists), Icons.AutoMirrored.Outlined.List) {
                    open = Open.LISTS
                },
            )
        }
        add(
            MenuAction(stringResource(R.string.community_note), Icons.AutoMirrored.Outlined.StickyNote2) {
                open = Open.NOTE
            },
        )
        if (relation.following) {
            val label = if (relation.showBoosts) R.string.community_hide_boosts else R.string.community_show_boosts
            add(
                MenuAction(stringResource(label), Icons.Outlined.Repeat, enabled) {
                    manage(CommunityAction.ShowBoosts(id, !relation.showBoosts))
                },
            )
        }
        if (!relation.blocking) {
            val label = if (relation.subscribed) R.string.community_unsubscribe else R.string.community_subscribe
            val icon = if (relation.subscribed) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications
            add(
                MenuAction(stringResource(label), icon, enabled) {
                    manage(CommunityAction.Subscribe(id, !relation.subscribed))
                },
            )
        }
        if (relation.followedBy) {
            add(
                MenuAction(stringResource(R.string.community_remove_follower), Icons.Outlined.PersonRemove, enabled) {
                    open = Open.REMOVE_FOLLOWER
                },
            )
        }
    }
    val safety = if (own) emptyList() else safety(reader, profile, model) { open = it }
    return ProfileActions(arrayOf(linkActions(account.url), general, safety)) {
        open = if (own) Open.EDIT else Open.NOTE
    }
}

@Composable
private fun safety(
    reader: ReaderContext,
    profile: SocialProfile,
    model: SocialViewModel,
    open: (Open) -> Unit,
): List<MenuAction> {
    val id = profile.account.id
    val relation = profile.relation
    val enabled = !model.sending(reader, id)
    fun undo(kind: ActionKind) = model.act(reader, SocialAction(kind, id))
    val mute = when {
        relation == null -> null

        relation.muting -> MenuAction(
            stringResource(R.string.profile_unmute),
            Icons.AutoMirrored.Outlined.VolumeUp,
            enabled,
        ) { undo(ActionKind.UNMUTE) }

        else -> MenuAction(
            stringResource(R.string.profile_mute),
            Icons.AutoMirrored.Outlined.VolumeOff,
            enabled,
            destructive = true,
        ) { open(Open.MUTE) }
    }
    val block = when {
        relation == null -> null

        relation.blocking -> MenuAction(
            stringResource(R.string.profile_unblock),
            Icons.Outlined.Block,
            enabled,
        ) { undo(ActionKind.UNBLOCK) }

        else -> MenuAction(
            stringResource(R.string.profile_block),
            Icons.Outlined.Block,
            enabled,
            destructive = true,
        ) { open(Open.BLOCK) }
    }
    return listOfNotNull(mute) + muteServerAction(reader, profile.account) + listOfNotNull(block) +
        reportAction(reader, ReportTarget.Person(profile.account))
}

@Composable
private fun NoteEditor(
    reader: ReaderContext,
    id: String,
    relation: SocialRelation,
    model: SocialViewModel,
    close: () -> Unit,
) {
    val original = rememberSaveable { relation.note }
    var text by rememberSaveable { mutableStateOf(original) }
    val form = rememberForm(model, "note", close)
    val length = text.codePointCount(0, text.length)
    FormDialog(form.close) {
        FormScreen(
            title = stringResource(R.string.community_note),
            confirm = stringResource(R.string.profile_save),
            changed = text != original,
            canConfirm = text != original && length <= NOTE_MAX,
            onConfirm = {
                model.manage(reader, SocialFeed(SocialKind.ACCOUNT, id), CommunityAction.Note(id, text), form.name)
            },
            onClose = form.close,
            sending = form.sending,
            failure = form.failure,
        ) {
            Text(
                stringResource(R.string.community_note_help),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                text,
                { text = it },
                Modifier.fillMaxWidth(),
                enabled = !form.sending,
                label = { Text(stringResource(R.string.community_note)) },
                minLines = 5,
                isError = length > NOTE_MAX,
                supportingText = { Text(stringResource(R.string.profile_count, length, NOTE_MAX)) },
            )
            if (text.isNotEmpty()) {
                TextButton(onClick = { text = "" }, enabled = !form.sending) {
                    Text(stringResource(R.string.community_note_clear))
                }
            }
        }
    }
}

/** What a form shows of the request that sends it. */
internal class FormState(
    val name: String,
    val sending: Boolean,
    val failure: dev.mycroblog.core.model.TimelineFailure?,
    val close: () -> Unit,
)

/** Closes the form [name] once the server has taken it, and forgets its failure with it. */
@Composable
internal fun rememberForm(model: SocialViewModel, name: String, close: () -> Unit): FormState {
    val finish = {
        model.closed(name)
        close()
    }
    val write = model.form(name)
    LaunchedEffect(write) { if (write == FormWrite.Saved) finish() }
    return FormState(name, write == FormWrite.Sending, (write as? FormWrite.Failed)?.failure, finish)
}

private const val NOTE_MAX = 2000

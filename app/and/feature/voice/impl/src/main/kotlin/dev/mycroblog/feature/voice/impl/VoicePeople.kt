package dev.mycroblog.feature.voice.impl

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AddModerator
import androidx.compose.material.icons.outlined.BackHand
import androidx.compose.material.icons.outlined.DoNotTouch
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.RemoveModerator
import androidx.compose.material.icons.outlined.VoiceOverOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.MotionRegion
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.social.EmojiCatalog

@Composable
private fun role(person: RoomMember) = stringResource(
    when {
        person.hosting -> R.string.voice_host
        person.cohost -> R.string.voice_co_host
        person.speaker -> R.string.voice_speaker
        else -> R.string.voice_listener
    },
)

/** One of the people who may talk. A ring tells whose voice is heard. */
@Composable
internal fun Speaker(person: RoomMember, session: VoiceSession?, catalog: EmojiCatalog?, open: () -> Unit) {
    val live = session != null && person.id in session.live
    val talking = session != null && person.id in session.sound.talking
    val state = when {
        session == null -> ""
        talking -> stringResource(R.string.voice_talking)
        live -> stringResource(R.string.voice_mic_on)
        else -> stringResource(R.string.voice_mic_off)
    }
    Column(
        Modifier.clickable(role = Role.Button, onClick = open).padding(8.dp)
            .semantics(mergeDescendants = true) { stateDescription = state },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            val ring = if (talking) MaterialTheme.colorScheme.primary else Color.Transparent
            Avatar(person.account.avatar, Modifier.border(3.dp, ring, CircleShape).padding(5.dp), size = 72.dp)
            if (session != null) {
                Surface(
                    Modifier.align(Alignment.BottomEnd),
                    shape = CircleShape,
                    color = if (live) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ) {
                    Icon(if (live) Icons.Filled.Mic else Icons.Filled.MicOff, null, Modifier.padding(4.dp).size(16.dp))
                }
            }
            Reaction(person, session, catalog, Modifier.align(Alignment.TopEnd))
        }
        RunsText(
            person.account.displayName,
            person.account.emojis,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center),
            maxLines = 1,
        )
        Text(
            role(person),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Listener(person: RoomMember, session: VoiceSession?, catalog: EmojiCatalog?, open: () -> Unit) {
    PersonRow(
        person.account,
        supporting = if (person.hosting || person.cohost) {
            { Text(role(person)) }
        } else {
            null
        },
        trailing = {
            Box {
                if (session?.reactions?.containsKey(person.id) == true) {
                    Reaction(person, session, catalog)
                } else if (person.hand) {
                    Icon(
                        Icons.Outlined.BackHand,
                        stringResource(R.string.voice_hand_up),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        onClick = open,
    )
}

@Composable
private fun Reaction(
    person: RoomMember,
    session: VoiceSession?,
    catalog: EmojiCatalog?,
    modifier: Modifier = Modifier,
) {
    val code = session?.reactions?.get(person.id) ?: return
    MotionRegion(code, modifier.widthIn(max = 112.dp)) { region ->
        Column(region) { ReactionGlyph(code, catalog?.get(code)) }
    }
}

/** What a host or co-host may do about [person]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonSheet(
    model: VoiceRoomViewModel,
    person: RoomMember,
    host: Boolean,
    profile: () -> Unit,
    close: () -> Unit,
) {
    var confirming by rememberSaveable(person.id) { mutableStateOf<RoomAction?>(null) }
    fun act(action: RoomAction) {
        close()
        model.act(action, person.id)
    }
    confirming?.let { action ->
        val remove = action == RoomAction.KICK
        val label = if (remove) R.string.voice_remove_participant else R.string.voice_transfer_host
        ConfirmDialog(
            title = stringResource(label),
            confirm = stringResource(label),
            message = stringResource(
                if (remove) R.string.voice_remove_warning else R.string.voice_transfer_warning,
                person.account.handle.orEmpty(),
            ),
            onConfirm = { act(action) },
            onDismiss = { confirming = null },
            destructive = remove,
        )
    }
    ModalBottomSheet(close) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            PersonRow(person.account)
            Entry(R.string.voice_view_profile, Icons.Outlined.AccountCircle) {
                close()
                profile()
            }
            if (person.speaker) {
                if (model.session?.live?.contains(person.id) == true) {
                    Entry(R.string.voice_mute, Icons.Outlined.MicOff) { act(RoomAction.MUTE) }
                }
                Entry(R.string.voice_revoke_speaking, Icons.Outlined.VoiceOverOff) { act(RoomAction.REVOKE) }
            } else {
                Entry(R.string.voice_allow_speaking, Icons.Outlined.Mic) { act(RoomAction.GRANT) }
            }
            if (person.hand) Entry(R.string.voice_dismiss_hand, Icons.Outlined.DoNotTouch) { act(RoomAction.DISMISS) }
            if (host) {
                if (person.cohost) {
                    Entry(R.string.voice_remove_co_host, Icons.Outlined.RemoveModerator) { act(RoomAction.DEMOTE) }
                } else {
                    Entry(R.string.voice_make_co_host, Icons.Outlined.AddModerator) { act(RoomAction.COHOST) }
                }
                Entry(R.string.voice_transfer_host, Icons.Outlined.Key) { confirming = RoomAction.HANDOVER }
            }
            Entry(R.string.voice_remove_participant, Icons.Outlined.PersonRemove, MaterialTheme.colorScheme.error) {
                confirming = RoomAction.KICK
            }
        }
    }
}

@Composable
internal fun Entry(label: Int, icon: ImageVector, color: Color = Color.Unspecified, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        leadingContent = {
            if (color == Color.Unspecified) Icon(icon, null) else Icon(icon, null, tint = color)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) { Text(stringResource(label), color = color) }
}

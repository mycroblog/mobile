package dev.mycroblog.feature.voice.impl

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RoomIcon
import dev.mycroblog.feature.voice.api.VoiceEditorKey
import dev.mycroblog.feature.voice.api.VoiceInvitationsKey
import dev.mycroblog.feature.voice.api.VoiceKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

fun EntryProviderScope<NavKey>.voiceEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    @Composable
    fun signedIn(up: (() -> Unit)?, content: @Composable (ReaderContext) -> Unit) {
        if (context == null) {
            AccountRequired(stringResource(R.string.voice_voice_chat), access(), onUp = up)
        } else {
            content(context)
        }
    }
    entry<VoiceKey> { key ->
        signedIn(navigateUp(key)) { reader ->
            val model = hiltViewModel<VoiceLobbyViewModel, VoiceLobbyViewModel.Factory>(key = reader.key) {
                it.create(reader)
            }
            VoiceLobby(model, navigateUp(key), navigate)
        }
    }
    entry<VoiceRoomKey> { key ->
        signedIn(navigateUp(key)) { reader ->
            val model = hiltViewModel<VoiceRoomViewModel, VoiceRoomViewModel.Factory>(key = reader.key) {
                it.create(reader, key.roomId)
            }
            VoiceRoomScreen(reader, model, navigateUp(key), navigate)
        }
    }
    entry<VoiceInvitationsKey> { key ->
        signedIn(navigateUp(key)) { reader ->
            val model = hiltViewModel<VoiceInvitationsViewModel, VoiceInvitationsViewModel.Factory>(key = reader.key) {
                it.create(reader, key.roomId)
            }
            VoiceInvitations(reader, model, navigateUp(key), navigate)
        }
    }
    entry<VoiceEditorKey> { key ->
        signedIn(navigateUp(key)) { reader ->
            val model = hiltViewModel<VoiceEditorViewModel, VoiceEditorViewModel.Factory>(key = reader.key) {
                it.create(reader, key.roomId)
            }
            val close = navigateUp(key) ?: {}
            VoiceEditor(reader, model, new = key.roomId == null, close) { room ->
                close()
                navigate(VoiceRoomKey(room))
            }
        }
    }
}

/** Whether the server lets the shown account open a room. Until it is known the server decides. */
@Composable
internal fun mayStartRooms(): Boolean = LocalReaderActions.current?.account?.rights?.startsRooms != false

/** The Unicode emoji before a room's name; a server's own is drawn by the caller. */
internal fun roomTitle(name: String, icon: RoomIcon?): String =
    if (icon == null || icon.emoji != null) name else "${icon.name} $name"

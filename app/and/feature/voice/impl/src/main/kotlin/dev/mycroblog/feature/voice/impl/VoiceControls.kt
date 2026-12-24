package dev.mycroblog.feature.voice.impl

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.BackHand
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.DoNotTouch
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.mycroblog.core.designsystem.PersonRow
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.designsystem.SwitchRow
import dev.mycroblog.core.designsystem.openAppSettings
import dev.mycroblog.core.model.AudioOutput
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.aloud
import dev.mycroblog.core.social.EmojiDialog
import dev.mycroblog.core.social.rememberEmojiCatalog

/** What the person does in the call, always at hand under the people. */
@Composable
internal fun CallControls(context: ReaderContext, model: VoiceRoomViewModel, session: VoiceSession, room: Room) {
    val me = room.people.find { it.id == context.accountId }
    var reacting by rememberSaveable { mutableStateOf(false) }
    var routing by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    if (reacting) {
        EmojiDialog(rememberEmojiCatalog(context), { reacting = false }) { model.act(RoomAction.REACT, it) }
    }
    if (routing) OutputSheet(session) { routing = false }
    if (leaving) LeaveSheet(model, room, me) { leaving = false }
    val microphone = rememberMicrophone(session, model::speak)
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            if (microphone.denied) MicrophoneDenied()
            NotificationHint()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (model.startingToSpeak && !session.mutingAvailable) {
                    Control(
                        R.string.voice_become_a_speaker,
                        Icons.Outlined.RecordVoiceOver,
                        Modifier.weight(1f),
                        enabled = false,
                        busy = true,
                    ) {}
                } else if (me?.speaker == true) {
                    val live = session.mutingAvailable
                    Control(
                        if (live) R.string.voice_mute else R.string.voice_unmute,
                        if (live) Icons.Filled.Mic else Icons.Filled.MicOff,
                        Modifier.weight(1f),
                        enabled = live || session.connected,
                        strong = live,
                    ) { microphone.toggle() }
                } else {
                    val (action, label, icon) = when {
                        room.canSpeak ->
                            Triple(RoomAction.SPEAK, R.string.voice_become_a_speaker, Icons.Outlined.RecordVoiceOver)

                        me?.hand == true ->
                            Triple(RoomAction.LOWER, R.string.voice_lower_hand, Icons.Outlined.DoNotTouch)

                        else -> Triple(RoomAction.RAISE, R.string.voice_raise_hand, Icons.Outlined.BackHand)
                    }
                    Control(
                        label,
                        icon,
                        Modifier.weight(1f),
                        enabled = session.connected && "$action:" !in model.changes.pending,
                    ) { if (action == RoomAction.SPEAK) microphone.speak() else model.act(action) }
                }
                Control(
                    R.string.voice_react,
                    Icons.Outlined.AddReaction,
                    Modifier.weight(1f),
                    enabled = session.connected,
                ) { reacting = true }
                Control(
                    R.string.voice_output,
                    session.sound.output?.kind?.icon ?: Icons.AutoMirrored.Outlined.VolumeUp,
                    Modifier.weight(1f),
                    enabled = session.sound.outputs.isNotEmpty(),
                ) { routing = true }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledIconButton(
                        // A host chooses first what becomes of the people who stay.
                        onClick = { if (me?.hosting == true && room.count > 1) leaving = true else session.hangUp() },
                        modifier = Modifier.size(56.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) { Icon(Icons.Filled.CallEnd, stringResource(R.string.voice_leave)) }
                    ControlLabel(R.string.voice_leave)
                }
            }
        }
    }
}

@Composable
private fun Control(
    label: Int,
    icon: ImageVector,
    modifier: Modifier,
    enabled: Boolean = true,
    strong: Boolean = false,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        val name = stringResource(label)
        val content = @Composable {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(24.dp).semantics { contentDescription = name },
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(icon, name)
            }
        }
        val size = Modifier.size(56.dp)
        if (strong) {
            FilledIconButton(onClick, size, enabled, content = content)
        } else {
            FilledTonalIconButton(onClick, size, enabled, content = content)
        }
        ControlLabel(label)
    }
}

/** The button says its name already. */
@Composable
private fun ControlLabel(label: Int) = Text(
    stringResource(label),
    Modifier.padding(top = 4.dp).clearAndSetSemantics {},
    style = MaterialTheme.typography.labelSmall,
    textAlign = TextAlign.Center,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
)

/** The microphone of [session] and the permission it needs. */
private class Microphone(val denied: Boolean, val toggle: () -> Unit, val speak: () -> Unit)

@Composable
private fun rememberMicrophone(session: VoiceSession, speak: (Boolean) -> Unit = {}): Microphone {
    val app = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) session.microphone(true)
    }
    val requestToSpeak = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        speak(granted)
    }
    LifecycleStartEffect(app) {
        if (app.mayRecord()) denied = false
        onStopOrDispose {}
    }
    return Microphone(
        denied,
        toggle = {
            when {
                session.mutingAvailable -> session.microphone(false)
                app.mayRecord() -> session.microphone(true)
                else -> request.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        speak = { if (app.mayRecord()) speak(true) else requestToSpeak.launch(Manifest.permission.RECORD_AUDIO) },
    )
}

private fun Context.mayRecord() =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
private fun MicrophoneDenied() {
    val activity: Activity = LocalActivity.current ?: return
    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.voice_allow_microphone_access_to_speak_you_can_still_listen),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        // The system asks no more after a second refusal.
        if (!activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            TextButton(activity::openAppSettings) { Text(stringResource(R.string.voice_open_settings)) }
        }
    }
}

/** Without notifications nothing outside the app shows the call. */
@Composable
private fun NotificationHint() {
    val context = LocalContext.current
    val manager = remember(context) { checkNotNull(context.getSystemService(NotificationManager::class.java)) }
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { enabled = it }
    LifecycleStartEffect(context) {
        enabled = manager.areNotificationsEnabled()
        onStopOrDispose {}
    }
    if (enabled) return
    TextButton(
        {
            if (Build.VERSION.SDK_INT >= 33 && !asked) {
                asked = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        },
        Modifier.padding(horizontal = 4.dp),
    ) { Text(stringResource(R.string.voice_controls)) }
}

private val AudioOutput.Kind.icon
    get() = when (this) {
        AudioOutput.Kind.BLUETOOTH -> Icons.Outlined.Bluetooth
        AudioOutput.Kind.WIRED -> Icons.Outlined.Headset
        AudioOutput.Kind.SPEAKER -> Icons.AutoMirrored.Outlined.VolumeUp
        AudioOutput.Kind.EARPIECE -> Icons.Outlined.PhoneInTalk
        AudioOutput.Kind.OTHER -> Icons.Outlined.Speaker
    }

/** The built-in ones carry the name of the phone. */
@Composable
private fun AudioOutput.label() = when (kind) {
    AudioOutput.Kind.SPEAKER -> stringResource(R.string.voice_output_speaker)
    AudioOutput.Kind.EARPIECE -> stringResource(R.string.voice_output_earpiece)
    AudioOutput.Kind.WIRED -> stringResource(R.string.voice_output_wired)
    else -> name
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OutputSheet(session: VoiceSession, close: () -> Unit) {
    ModalBottomSheet(close) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp).selectableGroup()) {
            Text(
                stringResource(R.string.voice_output),
                Modifier.padding(bottom = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            session.sound.outputs.forEach { output ->
                RadioRow(output.label(), output.id == session.sound.output?.id) {
                    session.play(output)
                    close()
                }
            }
        }
    }
}

/** What the phone does to the voice of the person before it is sent. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MicrophoneSheet(session: VoiceSession, close: () -> Unit) {
    val processing = session.processing
    val aloud = session.sound.output.aloud
    ModalBottomSheet(close) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp)) {
            Text(
                stringResource(R.string.voice_microphone),
                Modifier.padding(bottom = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            SwitchRow(
                stringResource(R.string.voice_automatic_volume),
                processing.automaticVolume,
                { session.process(processing.copy(automaticVolume = it)) },
            )
            SwitchRow(
                stringResource(R.string.voice_reduction),
                processing.reduction || aloud,
                { session.process(processing.copy(reduction = it)) },
                supporting = if (aloud) stringResource(R.string.voice_reduction_aloud) else null,
                enabled = !aloud,
            )
        }
    }
}

/** The room of a host who leaves goes to someone else, or ends. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LeaveSheet(model: VoiceRoomViewModel, room: Room, me: RoomMember?, close: () -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(close) {
        if (choosing) {
            Text(
                stringResource(R.string.voice_choose_host),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            LazyColumn(Modifier.navigationBarsPadding()) {
                items(room.people.filter { it.id != me?.id && !it.blocked }, key = { it.id }) { person ->
                    PersonRow(person.account) {
                        close()
                        model.handOverAndLeave(person.id)
                    }
                }
            }
        } else {
            Column(Modifier.navigationBarsPadding()) {
                Entry(R.string.voice_transfer_and_leave, Icons.Outlined.Key) { choosing = true }
                Entry(R.string.voice_end_room, Icons.Outlined.CallEnd, MaterialTheme.colorScheme.error) {
                    close()
                    model.act(RoomAction.END)
                }
            }
        }
    }
}

/** The running call under every other screen, clear of [insets]: a tap on it returns to the room. */
@Composable
fun VoiceCallBar(session: VoiceSession, insets: WindowInsets, modifier: Modifier = Modifier, onReturn: () -> Unit) {
    val microphone = rememberMicrophone(session)
    val room = session.room
    val live = session.mutingAvailable
    Surface(modifier, color = MaterialTheme.colorScheme.primaryContainer) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(insets).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f)
                    .clickable(onClickLabel = stringResource(R.string.voice_return), onClick = onReturn)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    room?.let { roomTitle(it.settings.name, it.icon) } ?: stringResource(R.string.voice_voice_chat),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(stringResource(session.status()), style = MaterialTheme.typography.bodySmall)
            }
            if (live || session.speaking) {
                IconButton(microphone.toggle) {
                    Icon(
                        if (live) Icons.Filled.Mic else Icons.Filled.MicOff,
                        stringResource(if (live) R.string.voice_mute else R.string.voice_unmute),
                    )
                }
            }
            IconButton(session::hangUp) {
                Icon(
                    Icons.Filled.CallEnd,
                    stringResource(R.string.voice_leave),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private fun VoiceSession.status() = when {
    !connected -> R.string.voice_connecting
    reconnecting -> R.string.voice_reconnecting
    sound.paused -> R.string.voice_paused
    mutingAvailable -> R.string.voice_mic_on
    else -> R.string.voice_mic_off
}

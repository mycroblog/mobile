package dev.mycroblog.feature.voice.impl

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.AccountAccess
import dev.mycroblog.core.designsystem.AccountRequired
import dev.mycroblog.core.designsystem.MotionRegion
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.social.EmojiCatalog
import dev.mycroblog.core.social.EmojiDialog
import dev.mycroblog.core.social.ReportButton
import dev.mycroblog.core.social.SocialError
import dev.mycroblog.core.social.rememberEmojiCatalog
import dev.mycroblog.feature.voice.api.VoiceKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey

fun EntryProviderScope<NavKey>.voiceEntries(
    navigateUp: (NavKey) -> (() -> Unit)?,
    access: () -> AccountAccess,
    context: ReaderContext?,
    navigate: (NavKey) -> Unit,
) {
    entry<VoiceKey> { key -> VoiceScreen(context, null, access, navigateUp(key), navigate) }
    entry<VoiceRoomKey> { key -> VoiceScreen(context, key.roomId, access, navigateUp(key), navigate) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceScreen(
    context: ReaderContext?,
    id: String?,
    access: () -> AccountAccess,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    val title = stringResource(R.string.voice_voice_chat)
    if (context == null) {
        AccountRequired(title, access(), onUp = up)
        return
    }
    val model: VoiceViewModel = hiltViewModel(key = context.key)
    var editor by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf("") }
    val active = model.active.current
    LaunchedEffect(context, id, active, active?.target) {
        model.attach(context, id)
        if (model.room == null && !model.closed && !model.busy) {
            if (id == null) model.load(context, history, tag) else model.show(context, id)
        }
    }
    val room = model.room
    val back = if (id == null && room != null && !model.joined) {
        {
            model.room = null
            model.load(context, history, tag)
        }
    } else {
        up
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(room?.settings?.name ?: title) }, navigationIcon = {
            if (back !=
                null
            ) {
                NavigateUpButton(back)
            }
        })
    }) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            SocialError(model.failure)
            if (active != null && !model.joined && !active.starting) {
                val currentId = active.room?.id
                if (active.context == context && currentId != null) {
                    TextButton(onClick = {
                        navigate(VoiceRoomKey(currentId))
                    }) { Text(stringResource(R.string.voice_return)) }
                } else {
                    Text(stringResource(R.string.voice_other_account))
                }
            }
            if (id == null && model.joined && !model.busy) {
                TextButton({ model.load(context, history, tag) }) { Text(stringResource(R.string.voice_browse)) }
            }
            if (room != null && !model.closed) {
                RoomControls(context, model) { editor = true }
            } else if (id != null || model.closed) {
                model.summary?.let {
                    Text(stringResource(if (it.available) R.string.voice_restricted else R.string.voice_ended))
                    if (it.name.isNotBlank()) Text(it.name)
                    if (it.detail.isNotBlank()) Text(it.detail)
                }
                if (model.closed) Text(stringResource(R.string.voice_disconnected))
                TextButton(onClick = {
                    if (id != null) {
                        model.show(context, id)
                    } else {
                        model.room = null
                        model.load(context, history, tag)
                    }
                }) { Text(stringResource(R.string.voice_refresh)) }
            } else {
                FlowRow {
                    Button(enabled = active == null && !model.busy, onClick = {
                        editor = true
                    }) { Text(stringResource(R.string.voice_start_a_room)) }
                    TextButton(enabled = !model.busy, onClick = {
                        history = !history
                        model.load(context, history, tag)
                    }) {
                        Text(
                            if (history) {
                                stringResource(
                                    R.string.voice_open_rooms,
                                )
                            } else {
                                stringResource(R.string.voice_history)
                            },
                        )
                    }
                }
                if (!history) {
                    OutlinedTextField(tag, {
                        tag = it
                    }, label = { Text(stringResource(R.string.voice_hashtag)) }, singleLine = true)
                }
                TextButton(onClick = {
                    model.load(context, history, tag)
                }) { Text(stringResource(R.string.voice_refresh)) }
                if (model.page.entries.isEmpty() && !model.busy) Text(stringResource(R.string.voice_no_rooms))
                LazyColumn(state = rememberTabListState()) {
                    items(model.page.entries, key = { it.id }) { entry ->
                        ListItem(
                            headlineContent = { Text(entry.name) },
                            supportingContent = {
                                Column {
                                    if (entry.detail.isNotEmpty()) Text(entry.detail)
                                    entry.openedAt?.let { time ->
                                        val zone = dev.mycroblog.core.designsystem.LocalTimeZone.current
                                        val start = java.text.DateFormat.getDateTimeInstance().apply {
                                            timeZone = zone
                                        }.format(java.util.Date(time))
                                        Text(stringResource(R.string.voice_open_time, start))
                                    }
                                    entry.endedAt?.let { time ->
                                        val zone = dev.mycroblog.core.designsystem.LocalTimeZone.current
                                        val end = java.text.DateFormat.getDateTimeInstance().apply {
                                            timeZone = zone
                                        }.format(java.util.Date(time))
                                        Text(stringResource(R.string.voice_end_time, end))
                                        Text(stringResource(reasonLabel(entry.endReason)))
                                    }
                                }
                            },
                            modifier = Modifier.clickable(enabled = entry.available) {
                                navigate(VoiceRoomKey(entry.id))
                            },
                        )
                    }
                    if (model.page.next != null) {
                        item {
                            TextButton(onClick = {
                                model.load(context, history, tag, true)
                            }) { Text(stringResource(R.string.voice_more)) }
                        }
                    }
                }
            }
        }
    }
    if (editor) {
        RoomEditor(room?.settings, model, { editor = false }) { settings ->
            if (room == null) {
                model.create(context, settings) { editor = false }
            } else {
                model.edit(context, settings) { editor = false }
            }
        }
    }
}

@Composable
private fun RoomControls(context: ReaderContext, model: VoiceViewModel, edit: () -> Unit) {
    val room = model.room ?: return
    val me = room.people.find { it.id == context.accountId }
    val host = me?.hosting == true
    val moderator = host || me?.cohost == true
    var ending by remember { mutableStateOf(false) }
    var moving by remember(room.id) { mutableStateOf<String?>(null) }
    var inviting by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val session = model.session
    val catalog = if (session != null) rememberEmojiCatalog(context) else null
    var reacting by remember(context, session) { mutableStateOf(false) }
    if (model.connected && reacting && catalog != null) {
        EmojiDialog(catalog, { reacting = false }) { code ->
            if (model.connected && session == model.session) model.act(context, RoomAction.REACT, code)
        }
    }
    var permissionSession by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted && model.connected && permissionSession == model.session) model.microphone(true)
        permissionSession = null
    }
    LazyColumn(state = rememberTabListState()) {
        item {
            Text(
                listOf(
                    room.settings.icon,
                    room.host,
                    "${room.count}/${room.settings.capacity}",
                    room.settings.visibility,
                ).filter(String::isNotBlank).joinToString(" · "),
            )
            Text(room.settings.description)
            if (me?.cohost !=
                true
            ) {
                room.hostId?.let { ReportButton(context, ReportTarget.Voice(it, room.settings.name, room.id)) }
            }
            Text(room.settings.tags.joinToString(" ") { "#$it" })
            FlowRow {
                if (!model.joined) {
                    val current = model.active.current
                    val previous = current?.movableSession
                    if (current == null) {
                        Button({ model.join(context) }, enabled = !model.busy) {
                            Text(stringResource(R.string.voice_join_with_microphone_off))
                        }
                    } else if (current.context == context && previous != null) {
                        Button({ moving = previous }, enabled = !model.busy) {
                            Text(stringResource(R.string.voice_move))
                        }
                    } else if (current.context == context) {
                        Text(stringResource(R.string.voice_leave_first))
                    }
                } else {
                    if (model.connected && me?.speaker == true) {
                        Button(onClick = {
                            if (model.mic) {
                                model.microphone(
                                    false,
                                )
                            } else {
                                permissionSession = model.session
                                permission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }, enabled = model.mic || !model.busy) {
                            Text(
                                if (model.mic) {
                                    stringResource(
                                        R.string.voice_mute,
                                    )
                                } else {
                                    stringResource(R.string.voice_turn_on_microphone)
                                },
                            )
                        }
                        if (!host) {
                            TextButton({
                                model.act(context, RoomAction.LISTEN)
                            }) { Text(stringResource(R.string.voice_listen_only)) }
                        }
                    } else if (model.connected) {
                        val action = when {
                            room.canSpeak -> RoomAction.SPEAK
                            me?.hand == true -> RoomAction.LOWER
                            else -> RoomAction.RAISE
                        }
                        TextButton({ model.act(context, action) }) {
                            Text(
                                when (action) {
                                    RoomAction.SPEAK -> stringResource(R.string.voice_become_a_speaker)
                                    RoomAction.LOWER -> stringResource(R.string.voice_lower_hand)
                                    else -> stringResource(R.string.voice_raise_hand)
                                },
                            )
                        }
                    } else {
                        Text(stringResource(R.string.voice_connecting))
                    }
                    if (!host ||
                        room.count == 1
                    ) {
                        TextButton({ model.leave() }) { Text(stringResource(R.string.voice_leave)) }
                    }
                }
                if (host) {
                    TextButton(edit) { Text(stringResource(R.string.voice_edit_room)) }
                    TextButton({ ending = true }) { Text(stringResource(R.string.voice_end_room)) }
                }
                if (moderator) {
                    TextButton({
                        inviting = !inviting
                        if (inviting) model.invites(context)
                    }) { Text(stringResource(R.string.voice_invitations)) }
                }
            }
            if (model.joined) BackgroundControls()
            if (denied) Text(stringResource(R.string.voice_allow_microphone_access_to_speak_you_can_still_listen))
            if (model.connected) {
                FlowRow {
                    listOf("👍", "👏", "❤️", "😂", "🎉", "🤔").forEach { emoji ->
                        TextButton({
                            model.act(context, RoomAction.REACT, emoji)
                        }, enabled = !model.busy) { Text(emoji) }
                    }
                    TextButton({ reacting = true }, enabled = !model.busy) {
                        Text(stringResource(R.string.voice_react))
                    }
                }
            }
            if (inviting && moderator) Invitations(context, model)
        }
        items(room.people, key = { it.id }) { person ->
            Participant(context, model, person, host, moderator, catalog)
        }
    }
    moving?.let { previous ->
        AlertDialog(
            onDismissRequest = { moving = null },
            title = { Text(stringResource(R.string.voice_confirm_move)) },
            confirmButton = {
                TextButton({
                    moving = null
                    model.move(context, previous)
                }) { Text(stringResource(R.string.voice_move)) }
            },
            dismissButton = { TextButton({ moving = null }) { Text(stringResource(R.string.voice_cancel)) } },
        )
    }
    if (ending) {
        AlertDialog(
            onDismissRequest = { ending = false },
            title = { Text(stringResource(R.string.voice_end_the_room_for_everyone)) },
            confirmButton = {
                TextButton({
                    ending = false
                    model.act(context, RoomAction.END)
                }) { Text(stringResource(R.string.voice_end_room)) }
            },
            dismissButton = { TextButton({ ending = false }) { Text(stringResource(R.string.voice_cancel)) } },
        )
    }
}

@Composable
private fun Participant(
    context: ReaderContext,
    model: VoiceViewModel,
    person: RoomMember,
    host: Boolean,
    moderator: Boolean,
    catalog: EmojiCatalog?,
) {
    val role = when {
        person.hosting -> stringResource(R.string.voice_host)
        person.cohost -> stringResource(R.string.voice_co_host)
        person.speaker -> stringResource(R.string.voice_speaker)
        else -> stringResource(R.string.voice_listener)
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val controls = moderator && person.id != context.accountId && !person.hosting
    ListItem(
        headlineContent = { Text(person.handle) },
        supportingContent = {
            Text(role + (if (person.hand) " ✋" else "") + (if (person.id in model.live) " 🎙" else ""))
        },
        trailingContent = model.reactions[person.id]?.let { code ->
            @Composable {
                MotionRegion(code, Modifier.widthIn(max = 112.dp)) { modifier ->
                    Column(modifier) { ReactionGlyph(code, catalog?.get(code)) }
                }
            }
        },
        modifier = Modifier.clickable(enabled = controls) { expanded = !expanded },
    )
    if (controls && expanded) {
        var confirming by remember(person.id, model.session) { mutableStateOf<String?>(null) }
        FlowRow {
            val actions = buildList {
                if (person.hand) add(RoomAction.DISMISS to stringResource(R.string.voice_dismiss_hand))
                if (person.speaker) add(RoomAction.MUTE to stringResource(R.string.voice_mute))
                add(RoomAction.GRANT to stringResource(R.string.voice_allow_speaking))
                add(RoomAction.REVOKE to stringResource(R.string.voice_revoke_speaking))
                if (host) {
                    add(
                        if (person.cohost) {
                            RoomAction.DEMOTE to stringResource(R.string.voice_remove_co_host)
                        } else {
                            RoomAction.COHOST to
                                stringResource(R.string.voice_make_co_host)
                        },
                    )
                    add(RoomAction.HANDOVER to stringResource(R.string.voice_transfer_host))
                }
                add(RoomAction.KICK to stringResource(R.string.voice_remove_participant))
            }
            actions.forEach { (action, label) ->
                TextButton({
                    when (action) {
                        RoomAction.HANDOVER, RoomAction.KICK -> confirming = action.name
                        else -> model.act(context, action, person.id)
                    }
                }) { Text(label) }
            }
            if (host) {
                TextButton({ confirming = "leave" }) { Text(stringResource(R.string.voice_transfer_and_leave)) }
            }
        }
        confirming?.let { target ->
            val remove = target == RoomAction.KICK.name
            val title = when {
                remove -> R.string.voice_remove_participant
                target == "leave" -> R.string.voice_transfer_and_leave
                else -> R.string.voice_transfer_host
            }
            val warning = if (remove) R.string.voice_remove_warning else R.string.voice_transfer_warning
            AlertDialog(
                onDismissRequest = { confirming = null },
                title = { Text(stringResource(title)) },
                text = { Text(stringResource(warning, person.handle)) },
                confirmButton = {
                    TextButton({
                        confirming = null
                        if (target == "leave") {
                            model.leave(person.id)
                        } else {
                            model.act(context, RoomAction.valueOf(target), person.id)
                        }
                    }, enabled = !model.busy && (host || remove)) { Text(stringResource(title)) }
                },
                dismissButton = {
                    TextButton({ confirming = null }) { Text(stringResource(R.string.voice_cancel)) }
                },
            )
        }
    }
}

@Composable
private fun Invitations(context: ReaderContext, model: VoiceViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.voice_account)) })
    TextButton({
        model.search(context, query)
    }, enabled = query.isNotBlank()) { Text(stringResource(R.string.voice_find_account)) }
    model.found.filter { it.id != context.accountId && it.handle?.drop(1)?.contains('@') == false }.forEach { user ->
        Text(user.handle.orEmpty())
        FlowRow {
            TextButton({
                model.act(context, RoomAction.INVITE, user.id)
            }) { Text(stringResource(R.string.voice_invite_listener)) }
            TextButton({
                model.act(context, RoomAction.INVITE_SPEAKER, user.id)
            }) { Text(stringResource(R.string.voice_invite_speaker)) }
        }
    }
    model.invitations.entries.forEach { invite ->
        Text(invite.name + " · " + invite.detail)
        TextButton({
            model.act(context, RoomAction.UNINVITE, invite.id)
        }) { Text(stringResource(R.string.voice_revoke_invitation)) }
    }
    if (model.invitations.next !=
        null
    ) {
        TextButton({ model.invites(context, true) }) { Text(stringResource(R.string.voice_more)) }
    }
}

@Composable
private fun RoomEditor(
    original: VoiceSettings?,
    model: VoiceViewModel,
    close: () -> Unit,
    save: (VoiceSettings) -> Unit,
) {
    var value by remember { mutableStateOf(original ?: VoiceSettings()) }
    var tags by remember { mutableStateOf(value.tags.joinToString(" ")) }
    var limit by remember { mutableStateOf(value.capacity?.toString().orEmpty()) }
    val hashtags = tags.split(Regex("[,\\s]+")).filter(String::isNotBlank)
    val withinLimits = value.name.codePointCount(0, value.name.length) <= 100 &&
        value.description.codePointCount(0, value.description.length) <= 500 && hashtags.size <= 5
    val validLimit = limit.isBlank() || (limit.toIntOrNull() ?: 0) >= 2
    AlertDialog(
        onDismissRequest = close,
        title = {
            Text(
                if (original ==
                    null
                ) {
                    stringResource(R.string.voice_start_a_room)
                } else {
                    stringResource(R.string.voice_edit_room)
                },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SocialError(model.failure)
                OutlinedTextField(value.name, {
                    value = value.copy(name = it, post = if (value.post == value.name) it else value.post)
                }, label = { Text(stringResource(R.string.voice_name)) }, singleLine = true)
                OutlinedTextField(value.icon, {
                    value = value.copy(icon = it)
                }, label = { Text(stringResource(R.string.voice_emoji)) })
                OutlinedTextField(value.description, {
                    value = value.copy(description = it)
                }, label = { Text(stringResource(R.string.voice_description)) })
                OutlinedTextField(tags, { tags = it }, label = { Text(stringResource(R.string.voice_hashtags)) })
                if (!withinLimits) Text(stringResource(R.string.voice_limits), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(limit, {
                    limit = it
                }, label = { Text(stringResource(R.string.voice_maximum_participants)) })
                Text(stringResource(R.string.voice_who_can_join), style = MaterialTheme.typography.titleMedium)
                Options(listOf("local", "followers", "following", "mutuals", "invited"), value.visibility) {
                    value =
                        value.copy(visibility = it)
                }
                Text(stringResource(R.string.voice_who_can_speak), style = MaterialTheme.typography.titleMedium)
                Options(listOf("everyone", "followers", "following", "mutuals", "manual"), value.speakers) {
                    value =
                        value.copy(speakers = it)
                }
                if (original == null && value.visibility in listOf("local", "followers")) {
                    FilterChip(
                        selected = value.post != null,
                        onClick = { value = value.copy(post = if (value.post == null) value.name else null) },
                        label = { Text(stringResource(R.string.voice_publish)) },
                    )
                    value.post?.let { text ->
                        OutlinedTextField(text, {
                            value = value.copy(post = it)
                        }, label = { Text(stringResource(R.string.voice_opening_post)) })
                        OutlinedTextField(value.postLanguage, {
                            value = value.copy(postLanguage = it)
                        }, label = { Text(stringResource(R.string.voice_language)) }, singleLine = true)
                        val audience = if (value.visibility == "followers") {
                            R.string.voice_followers_post
                        } else {
                            R.string.voice_local_post
                        }
                        Text(stringResource(audience))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                {
                    save(
                        value.copy(
                            tags = hashtags,
                            capacity = limit.toIntOrNull(),
                        ),
                    )
                },
                enabled = !model.busy && value.name.isNotBlank() && validLimit && withinLimits,
            ) {
                Text(stringResource(R.string.voice_save))
            }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.voice_cancel)) } },
    )
}

@Composable
private fun Options(options: List<String>, selection: String, choose: (String) -> Unit) {
    FlowRow {
        options.forEach { value ->
            FilterChip(selected = value == selection, onClick = {
                choose(value)
            }, label = {
                Text(
                    stringResource(
                        when (value) {
                            "local" -> R.string.voice_scope_local
                            "followers" -> R.string.voice_scope_followers
                            "following" -> R.string.voice_scope_following
                            "mutuals" -> R.string.voice_scope_mutuals
                            "invited" -> R.string.voice_scope_invited
                            "everyone" -> R.string.voice_scope_everyone
                            "manual" -> R.string.voice_scope_manual
                            else -> error("Unknown voice setting")
                        },
                    ),
                )
            })
        }
    }
}

@Composable
private fun BackgroundControls() {
    val context = LocalContext.current
    val manager = remember(context) { checkNotNull(context.getSystemService(NotificationManager::class.java)) }
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        enabled = granted
    }
    LifecycleStartEffect(context) {
        enabled = manager.areNotificationsEnabled()
        onStopOrDispose {}
    }
    Text(stringResource(R.string.voice_background), style = MaterialTheme.typography.bodySmall)
    if (!enabled) {
        TextButton(onClick = {
            if (Build.VERSION.SDK_INT >= 33 && !asked) {
                asked = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }) { Text(stringResource(R.string.voice_controls)) }
    }
}

private fun reasonLabel(reason: String?) = when (reason) {
    "host" -> R.string.voice_end_host
    "empty" -> R.string.voice_end_empty
    "host_disconnected" -> R.string.voice_end_host_disconnected
    "host_ineligible" -> R.string.voice_end_host_ineligible
    "moderator" -> R.string.voice_end_moderator
    "time_limit" -> R.string.voice_end_time_limit
    "disabled" -> R.string.voice_end_disabled
    "host_absent" -> R.string.voice_end_host_absent
    "unattended" -> R.string.voice_end_unattended
    else -> R.string.voice_ended
}

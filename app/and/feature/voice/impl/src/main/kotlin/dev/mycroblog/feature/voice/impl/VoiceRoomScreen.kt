package dev.mycroblog.feature.voice.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.SectionHeader
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.failureMessage
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ReportTarget
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomMember
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.social.rememberEmojiCatalog
import dev.mycroblog.core.social.reportAction
import dev.mycroblog.feature.profile.api.AccountProfileKey
import dev.mycroblog.feature.voice.api.VoiceEditorKey
import dev.mycroblog.feature.voice.api.VoiceInvitationsKey
import kotlinx.coroutines.delay

/** A room: who is in it, and the call when this device joined it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceRoomScreen(
    context: ReaderContext,
    model: VoiceRoomViewModel,
    up: (() -> Unit)?,
    navigate: (NavKey) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current
    val session = model.session
    val joined = model.joined
    LaunchedEffect(model.active.current) { model.attach() }
    LaunchedEffect(model, joined, session?.closed) {
        // The call follows the room by itself. From outside it is read again while the reader looks at it.
        if (joined || session?.starting == true) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.refresh(pulled = false)
                delay(PREVIEW_MILLIS)
            }
        }
    }
    LaunchedEffect(session?.exit) { if (session?.exit == RoomExit.LEFT) up?.invoke() }
    val room = model.room
    val summary = model.summary
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val icon = room?.icon ?: summary?.icon
                    val name = room?.settings?.name ?: summary?.name.orEmpty()
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        icon?.emoji?.let { ReactionGlyph(it.shortcode, it) }
                        Text(
                            roomTitle(name, icon).ifBlank { stringResource(R.string.voice_voice_chat) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
                actions = { if (room != null) RoomMenu(context, model, room, navigate) },
            )
        },
        bottomBar = {
            if (room != null) {
                if (session != null && joined) CallControls(context, model, session, room) else JoinBar(context, model)
            }
        },
        snackbarHost = {
            val call = session?.takeIf { it.joined }
            ChangeFailures(model.changes.failure ?: call?.failure) {
                model.changes.failure = null
                call?.failure = null
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (session?.starting == true || session?.reconnecting == true || (joined && session?.connected != true)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (joined && session != null) CallNotices(session)
            val exit = session?.exit
            val failure = model.load.failure
            when {
                exit != null && exit != RoomExit.LEFT && !joined -> Ended(exit, session, model, up)

                room != null -> {
                    if (failure != null && !joined) FailureBanner(failure, { model.refresh(pulled = false) })
                    PullToRefreshBox(
                        model.load.refreshing,
                        { if (!joined) model.refresh() },
                        Modifier.fillMaxSize(),
                    ) { People(context, model, room, navigate) }
                }

                summary != null -> Unavailable(summary, model)

                failure != null -> FailureState(failure, { model.refresh(pulled = false) })

                else -> LoadingState()
            }
        }
    }
}

/** What the reader may do besides talking. */
@Composable
private fun RoomMenu(context: ReaderContext, model: VoiceRoomViewModel, room: Room, navigate: (NavKey) -> Unit) {
    val me = room.people.find { it.id == context.accountId }
    val host = me?.hosting == true
    var ending by rememberSaveable { mutableStateOf(false) }
    if (ending) {
        ConfirmDialog(
            title = stringResource(R.string.voice_end_the_room_for_everyone),
            confirm = stringResource(R.string.voice_end_room),
            onConfirm = {
                ending = false
                model.act(RoomAction.END)
            },
            onDismiss = { ending = false },
            destructive = true,
        )
    }
    OverflowMenu(
        buildList {
            if (host || me?.cohost == true) {
                add(
                    MenuAction(stringResource(R.string.voice_invitations), Icons.Outlined.PersonAdd) {
                        navigate(VoiceInvitationsKey(room.id))
                    },
                )
            }
            if (host) {
                add(
                    MenuAction(stringResource(R.string.voice_edit_room), Icons.Outlined.Edit) {
                        navigate(VoiceEditorKey(room.id))
                    },
                )
            }
            if (model.joined && me?.speaker == true && !host) {
                add(
                    MenuAction(stringResource(R.string.voice_listen_only), Icons.Outlined.Headset) {
                        model.act(RoomAction.LISTEN)
                    },
                )
            }
        },
        if (host) {
            listOf(
                MenuAction(stringResource(R.string.voice_end_room), Icons.Outlined.CallEnd, destructive = true) {
                    ending = true
                },
            )
        } else {
            reportAction(context, ReportTarget.Voice(room.host.id, room.settings.name, room.id))
        },
    )
}

@Composable
private fun People(context: ReaderContext, model: VoiceRoomViewModel, room: Room, navigate: (NavKey) -> Unit) {
    val session = model.session?.takeIf { it.joined }
    val catalog = if (session != null) rememberEmojiCatalog(context) else null
    val me = room.people.find { it.id == context.accountId }
    val host = me?.hosting == true
    val moderator = session != null && (host || me?.cohost == true)
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val open = { person: RoomMember ->
        if (moderator && person.id != context.accountId && !person.hosting) {
            chosen = person.id
        } else {
            navigate(AccountProfileKey(person.id))
        }
    }
    room.people.find { it.id == chosen }?.let { person ->
        PersonSheet(model, person, host, { navigate(AccountProfileKey(person.id)) }) { chosen = null }
    }
    val (speakers, listeners) = room.people.partition { it.speaker }
    LazyVerticalGrid(
        GridCells.Adaptive(112.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        wide("about") { About(room) }
        wide("speakers") { SectionHeader(stringResource(R.string.voice_speakers)) }
        items(speakers, key = { it.id }, contentType = { "speaker" }) { person ->
            Speaker(person, session, catalog) { open(person) }
        }
        if (listeners.isNotEmpty()) {
            wide("listeners") { SectionHeader(stringResource(R.string.voice_listeners)) }
            items(
                listeners,
                key = { it.id },
                span = { GridItemSpan(maxLineSpan) },
                contentType = { "listener" },
            ) { person -> Listener(person, session, catalog) { open(person) } }
        }
    }
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

@Composable
private fun About(room: Room) {
    val settings = room.settings
    Column(Modifier.padding(16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (settings.description.isNotBlank()) {
            Text(settings.description, style = MaterialTheme.typography.bodyLarge)
        }
        if (settings.tags.isNotEmpty()) {
            Text(settings.tags.joinToString(" ") { "#$it" }, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            stringResource(scopeLabel(settings.visibility)) + " · " + peopleCount(room.count, settings.capacity),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** How the reader gets into the room. */
@Composable
private fun JoinBar(context: ReaderContext, model: VoiceRoomViewModel) {
    val current = model.active.current
    val previous = current?.takeIf { it.context == context }?.movableSession
    var moving by remember { mutableStateOf<String?>(null) }
    moving?.let { session ->
        ConfirmDialog(
            title = stringResource(R.string.voice_confirm_move),
            confirm = stringResource(R.string.voice_move),
            onConfirm = {
                moving = null
                model.move(session)
            },
            onDismiss = { moving = null },
        )
    }
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                current == null -> {
                    Button(model::join, Modifier.fillMaxWidth()) { Text(stringResource(R.string.voice_join)) }
                    Text(
                        stringResource(R.string.voice_join_muted),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                model.session === current -> Text(stringResource(R.string.voice_connecting))

                previous != null -> Button({ moving = previous }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.voice_move))
                }

                else -> Text(
                    stringResource(
                        if (current.context == context) R.string.voice_leave_first else R.string.voice_other_account,
                    ),
                )
            }
        }
    }
}

@Composable
private fun Ended(exit: RoomExit, session: VoiceSession?, model: VoiceRoomViewModel, up: (() -> Unit)?) {
    val rejoins = exit == RoomExit.LOST || exit == RoomExit.REPLACED
    StateMessage(
        stringResource(
            when (exit) {
                RoomExit.ENDED -> R.string.voice_ended
                RoomExit.REPLACED -> R.string.voice_replaced
                RoomExit.REMOVED -> R.string.voice_removed
                RoomExit.LOST, RoomExit.LEFT -> R.string.voice_disconnected
            },
        ),
        icon = Icons.Outlined.CallEnd,
        message = session?.failure?.let { failureMessage(it) },
        action = when {
            rejoins -> stringResource(R.string.voice_rejoin)
            up != null -> stringResource(R.string.voice_back)
            else -> null
        },
        onAction = { if (rejoins) model.join() else up?.invoke() },
    )
}

@Composable
private fun Unavailable(room: RoomEntry, model: VoiceRoomViewModel) {
    StateMessage(
        stringResource(if (room.available) R.string.voice_restricted else R.string.voice_ended),
        icon = Icons.Outlined.Headset,
        message = room.description.ifBlank { null },
        action = if (room.available) stringResource(R.string.voice_refresh) else null,
        onAction = { model.refresh(pulled = false) },
    )
}

/** What stands in the way of hearing the room, and the way out of it. */
@Composable
private fun CallNotices(session: VoiceSession) {
    if (session.sound.paused) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.voice_paused), Modifier.weight(1f))
                TextButton(session::resume) { Text(stringResource(R.string.voice_resume)) }
            }
        }
    }
    val status = when {
        session.reconnecting -> R.string.voice_reconnecting
        !session.connected -> R.string.voice_connecting
        else -> return
    }
    Text(
        stringResource(status),
        Modifier.padding(16.dp, 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Tells once why a change was refused. */
@Composable
internal fun ChangeFailures(failure: TimelineFailure?, told: () -> Unit) {
    val snackbars = remember { SnackbarHostState() }
    val message = failure?.let { failureMessage(it) }
    LaunchedEffect(failure) {
        if (message == null) return@LaunchedEffect
        snackbars.showSnackbar(message, withDismissAction = true)
        told()
    }
    SnackbarHost(snackbars)
}

private const val PREVIEW_MILLIS = 15_000L

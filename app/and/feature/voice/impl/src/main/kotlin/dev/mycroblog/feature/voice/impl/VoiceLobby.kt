package dev.mycroblog.feature.voice.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.navigation3.runtime.NavKey
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.FailureBanner
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.LoadOlderAtEnd
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.ReadingList
import dev.mycroblog.core.designsystem.SearchField
import dev.mycroblog.core.designsystem.StateMessage
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.designsystem.pageFooter
import dev.mycroblog.core.designsystem.post.ReactionGlyph
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.designsystem.rememberTabListState
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.feature.voice.api.VoiceEditorKey
import dev.mycroblog.feature.voice.api.VoiceRoomKey
import kotlinx.coroutines.delay

/** The rooms that are open now, and those this account was in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceLobby(model: VoiceLobbyViewModel, up: (() -> Unit)?, navigate: (NavKey) -> Unit) {
    val query = model.query
    val starts = mayStartRooms()
    val canStart = starts && model.active.current == null
    LifecycleStartEffect(model) {
        // People come and go while the reader is elsewhere.
        if (!model.load.loading) model.refresh(pulled = false)
        onStopOrDispose {}
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.voice_voice_chat)) },
                navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            )
        },
        floatingActionButton = {
            if (canStart) {
                ExtendedFloatingActionButton(
                    modifier = Modifier.besideReading(),
                    text = { Text(stringResource(R.string.voice_start_a_room)) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    onClick = { navigate(VoiceEditorKey()) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(if (query.history) 1 else 0, Modifier.readingColumn()) {
                Tab(!query.history, { model.show(query.copy(history = false)) }, text = {
                    Text(stringResource(R.string.voice_open_rooms))
                })
                Tab(query.history, { model.show(query.copy(history = true)) }, text = {
                    Text(stringResource(R.string.voice_history))
                })
            }
            if (!query.history) TagField(query.tag) { model.show(query.copy(tag = it)) }
            Rooms(model, canStart, navigate)
        }
    }
}

@Composable
private fun TagField(tag: String, change: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(tag) }
    LaunchedEffect(text) {
        delay(300)
        change(text.trim().removePrefix("#"))
    }
    SearchField(
        text,
        stringResource(R.string.voice_filter_tag),
        { text = it },
        Modifier.readingColumn().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Rooms(model: VoiceLobbyViewModel, canStart: Boolean, navigate: (NavKey) -> Unit) {
    val load = model.load
    val page = model.page
    val query = model.query
    val list = rememberTabListState()
    LaunchedEffect(query) { if (page == null) list.scrollToItem(0) }
    LoadOlderAtEnd(
        list,
        canLoad = page?.next != null && !load.loading && !load.loadingOlder && load.olderFailure == null,
        onLoadOlder = model::loadOlder,
    )
    val failure = load.failure
    if (failure != null && page != null) FailureBanner(failure, { model.refresh(pulled = false) })
    PullToRefreshBox(load.refreshing, { model.refresh() }, Modifier.fillMaxSize()) {
        when {
            page == null && failure != null -> FailureState(failure, { model.refresh(pulled = false) })

            page == null -> LoadingState()

            page.entries.isEmpty() && query.history -> StateMessage(
                stringResource(R.string.voice_no_history),
                icon = Icons.Outlined.History,
                message = stringResource(R.string.voice_no_history_hint),
            )

            page.entries.isEmpty() -> StateMessage(
                if (query.tag.isEmpty()) {
                    stringResource(R.string.voice_no_rooms)
                } else {
                    stringResource(R.string.voice_no_tagged_rooms, query.tag)
                },
                icon = Icons.Outlined.Headset,
                message = if (canStart) stringResource(R.string.voice_no_rooms_hint) else null,
            )

            else -> ReadingList(
                Modifier.fillMaxSize(),
                list,
                contentPadding = PaddingValues(top = 8.dp, bottom = if (canStart) 88.dp else 8.dp),
            ) {
                items(page.entries, key = { it.id }) { room ->
                    val open = { navigate(VoiceRoomKey(room.id)) }
                    if (query.history) PastRoom(room, open) else OpenRoom(room, open)
                }
                pageFooter(load.loadingOlder, load.olderFailure, model::loadOlder)
            }
        }
    }
}

@Composable
private fun OpenRoom(room: RoomEntry, open: () -> Unit) {
    Card(open, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                room.icon?.emoji?.let { ReactionGlyph(it.shortcode, it) }
                Text(roomTitle(room.name, room.icon), style = MaterialTheme.typography.titleMedium)
            }
            if (room.description.isNotBlank()) {
                Text(
                    room.description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (room.tags.isNotEmpty()) {
                Text(
                    room.tags.joinToString(" ") { "#$it" },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    room.host?.let { host ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(host.avatar, size = 24.dp)
                            RunsText(
                                host.displayName,
                                host.emojis,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                            )
                        }
                    }
                }
                room.count?.let { count ->
                    Icon(
                        Icons.Outlined.Group,
                        null,
                        Modifier.padding(end = 4.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(peopleCount(count, room.capacity), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
internal fun peopleCount(count: Int, capacity: Int?): String = if (capacity == null) {
    pluralStringResource(R.plurals.voice_people, count, count)
} else {
    pluralStringResource(R.plurals.voice_people_of, count, count, capacity)
}

/** The page of a room that ended tells no more than this row. */
@Composable
private fun PastRoom(room: RoomEntry, open: () -> Unit) {
    val details: @Composable () -> Unit = {
        Column {
            room.openedAt?.let { Text(stringResource(R.string.voice_open_time, readerDate(it))) }
            room.endedAt?.let {
                Text(stringResource(R.string.voice_end_time, readerDate(it)))
                Text(stringResource(reasonLabel(room.endReason)))
            }
        }
    }
    if (room.available) {
        ListItem(open, supportingContent = details, trailingContent = {
            Text(stringResource(R.string.voice_open_now), color = MaterialTheme.colorScheme.primary)
        }) { Text(room.name) }
    } else {
        ListItem(supportingContent = details) { Text(room.name) }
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
    else -> R.string.voice_room_ended
}

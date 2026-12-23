package dev.mycroblog.feature.events.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.Avatar
import dev.mycroblog.core.designsystem.LocalReaderActions
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.designsystem.post.RunsText
import dev.mycroblog.core.designsystem.readingColumn
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.feature.events.api.EventEditorKey
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.events.api.EventRemindersKey
import java.time.Instant
import java.time.format.TextStyle

private enum class EventScope(@param:StringRes val label: Int, @param:StringRes val empty: Int) {
    UPCOMING(R.string.event_upcoming, R.string.event_none),
    PAST(R.string.event_past, R.string.event_none_past),
    MINE(R.string.event_mine, R.string.event_none_mine),
}

@Composable
internal fun EventScreen.EventList() {
    var shown by rememberSaveable { mutableStateOf(EventScope.UPCOMING) }
    // Until the server has said who may, it decides.
    val creates = LocalReaderActions.current?.account?.rights?.createsEvents != false
    val feed = EventFeed(
        EventSection.LIST,
        organizer = reader.accountId.takeIf { shown == EventScope.MINE },
        ended =
            shown == EventScope.PAST,
    )
    val page = page(feed)
    EventFrame(
        R.string.event_events,
        actions = {
            IconButton({ navigate(EventRemindersKey) }) {
                Icon(Icons.Outlined.NotificationsNone, stringResource(R.string.event_reminders))
            }
        },
        button = {
            if (creates) {
                ExtendedFloatingActionButton(
                    modifier = Modifier.besideReading(),
                    text = { Text(stringResource(R.string.event_create)) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    onClick = { navigate(EventEditorKey()) },
                )
            }
        },
    ) {
        Column {
            SingleChoiceSegmentedButtonRow(
                Modifier.readingColumn().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                EventScope.entries.forEachIndexed { index, scope ->
                    SegmentedButton(
                        shown == scope,
                        { shown = scope },
                        SegmentedButtonDefaults.itemShape(index, EventScope.entries.size),
                    ) {
                        Text(stringResource(scope.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            key(feed) {
                EventRows(
                    feed,
                    page,
                    page.events.size,
                    EmptyFeed(
                        stringResource(shown.empty),
                        Icons.Outlined.Event,
                        if (creates && shown != EventScope.PAST) stringResource(R.string.event_none_hint) else null,
                    ),
                    if (creates) BUTTON_SPACE else 16,
                ) {
                    itemsIndexed(page.events, key = { _, event -> event.id }) { index, event ->
                        EventCard(event, page.people.getOrNull(index)?.account) { navigate(EventKey(event.id)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventCard(event: EventInfo, host: Account?, open: () -> Unit) {
    Card(open, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            DateBlock(event)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    event.settings.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                EventTime(event)
                if (host != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(host.avatar, size = 20.dp)
                        RunsText(
                            host.displayName,
                            host.emojis,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    }
                }
                val answer = if (event.invited &&
                    event.answer == null
                ) {
                    R.string.event_invitation
                } else {
                    answers[event.answer]
                }
                Text(
                    listOfNotNull(goingCount(event), answer?.let { stringResource(it) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** When the event is, or why it has no time. */
@Composable
internal fun EventTime(event: EventInfo) {
    if (event.state == "canceled") {
        Text(stringResource(R.string.event_canceled), color = MaterialTheme.colorScheme.error)
    }
    Text(
        if (event.state == "unscheduled") {
            stringResource(R.string.event_unscheduled)
        } else {
            event.date.label(event.settings.timeZone)
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun goingCount(event: EventInfo): String {
    val limit = event.settings.capacity
    return if (limit > 0) {
        pluralStringResource(R.plurals.event_going_of, event.going, event.going, limit)
    } else {
        pluralStringResource(R.plurals.event_going_count, event.going, event.going)
    }
}

/** The day of the event at a glance. The time next to it says the same in words. */
@Composable
private fun DateBlock(event: EventInfo) {
    Surface(
        Modifier.size(56.dp).clearAndSetSemantics {},
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            when (event.state) {
                "unscheduled" -> Icon(Icons.Outlined.HowToVote, null)

                "canceled" -> Icon(Icons.Outlined.EventBusy, null)

                else -> {
                    val locale = LocalConfiguration.current.locales[0]
                    val zone = LocalTimeZone.current.toZoneId()
                    val day = remember(event.date.start, zone) { Instant.ofEpochMilli(event.date.start).atZone(zone) }
                    Text(
                        day.month.getDisplayName(TextStyle.SHORT, locale),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

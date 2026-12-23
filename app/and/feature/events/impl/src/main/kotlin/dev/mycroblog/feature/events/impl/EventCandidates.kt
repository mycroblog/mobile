package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ConfirmDialog
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.MenuAction
import dev.mycroblog.core.designsystem.OverflowMenu
import dev.mycroblog.core.designsystem.besideReading
import dev.mycroblog.core.model.EventCandidateInfo
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.social.EmptyFeed
import dev.mycroblog.feature.events.api.EventVotesKey
import java.time.ZoneId

/** The dates to choose from, and what everyone thinks of them. */
@Composable
internal fun EventScreen.Candidates(id: String) {
    val feed = EventFeed(EventSection.DATES, id)
    val page = page(feed)
    val event = event(id)
    val open = event?.state == "unscheduled"
    val adds = open && event.manager && page.loaded && page.dates.size < MAX_DATES
    var adding by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    var withdrawing by rememberSaveable { mutableStateOf<String?>(null) }
    if (event != null) {
        val zone = event.settings.timeZone
        page.dates.find { it.id == confirming }?.let { date ->
            ConfirmDialog(
                title = stringResource(R.string.event_confirm_title),
                message = date.date.label(zone),
                confirm = stringResource(R.string.event_confirm),
                onConfirm = {
                    confirming = null
                    model.change(feed, date.id, EventChange.Confirm(date.id))
                },
                onDismiss = { confirming = null },
            )
        }
        page.dates.find { it.id == withdrawing }?.let { date ->
            ConfirmDialog(
                title = stringResource(R.string.event_withdraw_title),
                message = date.date.label(zone) + "\n\n" + stringResource(R.string.event_withdraw_note),
                confirm = stringResource(R.string.event_withdraw),
                onConfirm = {
                    withdrawing = null
                    model.change(feed, date.id, EventChange.Withdraw(date.id))
                },
                onDismiss = { withdrawing = null },
                destructive = true,
            )
        }
        if (adding) AddDate(feed, event, page.dates.map { it.date }) { adding = false }
    }
    EventFrame(
        R.string.event_dates,
        button = {
            if (adds) {
                ExtendedFloatingActionButton(
                    modifier = Modifier.besideReading(),
                    text = { Text(stringResource(R.string.event_add_date)) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    onClick = { adding = true },
                )
            }
        },
    ) {
        EventRows(
            feed,
            page,
            page.dates.size,
            EmptyFeed(stringResource(R.string.event_no_dates), Icons.Outlined.HowToVote),
            if (adds) BUTTON_SPACE else 16,
        ) {
            items(page.dates, key = { it.id }) { date ->
                Candidate(feed, event, date, page.dates.size > 1, { confirming = date.id }) { withdrawing = date.id }
            }
        }
    }
}

@Composable
private fun EventScreen.Candidate(
    feed: EventFeed,
    event: EventInfo?,
    candidate: EventCandidateInfo,
    several: Boolean,
    confirm: () -> Unit,
    withdraw: () -> Unit,
) {
    val open = event?.state == "unscheduled"
    val enabled = candidate.id !in model.pending
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (candidate.confirmed) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                stringResource(R.string.event_confirmed),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Text(
                        candidate.date.label(event?.settings?.timeZone.orEmpty()),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.event_counts, candidate.yes, candidate.maybe, candidate.no),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OverflowMenu(
                    buildList {
                        add(
                            MenuAction(stringResource(R.string.event_ballots)) {
                                navigate(EventVotesKey(checkNotNull(feed.eventId), candidate.id))
                            },
                        )
                        if (open && event.manager) {
                            add(
                                MenuAction(
                                    stringResource(R.string.event_confirm),
                                    enabled = enabled,
                                    onClick = confirm,
                                ),
                            )
                        }
                    },
                    if (open && event.manager && several) {
                        listOf(
                            MenuAction(
                                stringResource(R.string.event_withdraw),
                                enabled = enabled,
                                destructive = true,
                                onClick = withdraw,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
            }
            if (open) {
                ChoiceButtons(votes, candidate.vote, enabled) {
                    model.change(feed, candidate.id, EventChange.Vote(candidate.id, it))
                }
            }
        }
    }
}

@Composable
private fun EventScreen.AddDate(feed: EventFeed, event: EventInfo, taken: List<EventDate>, close: () -> Unit) {
    val first = rememberSaveable { tomorrow().start }
    var start by rememberSaveable { mutableStateOf(first) }
    var end by rememberSaveable { mutableStateOf(first + HOUR) }
    val date = EventDate(start, end)
    val valid = date.valid(System.currentTimeMillis())
    val error = when {
        !valid -> stringResource(R.string.event_dates_hint)
        date in taken -> stringResource(R.string.event_date_taken)
        else -> null
    }
    val zone = runCatching { ZoneId.of(event.settings.timeZone) }.getOrDefault(ZoneId.systemDefault())
    DisposableEffect(model) { onDispose { model.formClosed() } }
    FormDialog(close) {
        FormScreen(
            title = stringResource(R.string.event_add_date),
            confirm = stringResource(R.string.event_add),
            changed = date != EventDate(first, first + HOUR),
            canConfirm = error == null,
            onConfirm = { model.change(feed, "date", EventChange.AddDate(date), close) },
            onClose = close,
            sending = "date" in model.pending,
            failure = model.formFailure,
        ) {
            DateFields(date, zone, error) {
                start = it.start
                end = it.end
            }
        }
    }
}

internal const val MAX_DATES = 20

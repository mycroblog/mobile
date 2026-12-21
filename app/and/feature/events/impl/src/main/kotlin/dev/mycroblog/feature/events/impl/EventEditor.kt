package dev.mycroblog.feature.events.impl

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPlaces
import dev.mycroblog.core.model.EventReminderSettings
import dev.mycroblog.core.model.EventSettings
import dev.mycroblog.feature.events.api.EventVotesKey
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

private const val DAY = 86400000L

internal fun EventDate.valid(now: Long): Boolean = start > now && start <= Instant.ofEpochMilli(
    now,
).atZone(ZoneId.of("UTC")).plusYears(1).toInstant().toEpochMilli() &&
    end > start && end - start <= 7 * DAY

internal fun validUrl(value: String) = runCatching {
    val url = URI(value)
    value.length <= 2000 && url.scheme?.lowercase() in listOf("https", "http") && !url.host.isNullOrBlank() &&
        url.userInfo == null
}.getOrDefault(false)

internal fun EventPlaces.valid(): Boolean {
    if (venue.length > 100 || address.length > 500 || linkName.length > 100) return false
    if (venue.isBlank() != address.isBlank()) return false
    if (map.isNotBlank() && (venue.isBlank() || !validUrl(map))) return false
    if (link.isBlank() != linkName.isBlank()) return false
    return link.isBlank() || validUrl(link)
}

@Composable
internal fun EventDate.label(zone: String): String =
    label(zone, dev.mycroblog.core.designsystem.LocalTimeZone.current.toZoneId())

internal fun EventDate.label(zone: String, viewerZone: ZoneId): String {
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    fun line(location: ZoneId): String = with(formatter.withZone(location)) {
        format(Instant.ofEpochMilli(start)) + " – " + format(Instant.ofEpochMilli(end)) + " · " + location.id
    }
    val eventZone = runCatching { ZoneId.of(zone) }.getOrDefault(viewerZone)
    return if (eventZone == viewerZone) line(viewerZone) else line(viewerZone) + "\n" + line(eventZone)
}

private fun tomorrow(): EventDate {
    val start = Instant.now().truncatedTo(ChronoUnit.HOURS).toEpochMilli() + DAY
    return EventDate(start, start + 3600000)
}

@Composable
private fun DateControl(label: Int, value: Long, zone: String, change: (Long) -> Unit) {
    val context = LocalContext.current
    val local = Instant.ofEpochMilli(value).atZone(runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault()))
    OutlinedButton(onClick = {
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                val picked = java.time.LocalDate.of(year, month + 1, day).atTime(hour, minute).atZone(local.zone)
                change(picked.toInstant().toEpochMilli())
            }, local.hour, local.minute, DateFormat.is24HourFormat(context)).show()
        }, local.year, local.monthValue - 1, local.dayOfMonth).show()
    }) {
        Text(stringResource(label) + " · " + local.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)))
    }
}

@Composable
private fun DateEditor(date: EventDate, zone: String, change: (EventDate) -> Unit) {
    DateControl(R.string.event_start, date.start, zone) { change(EventDate(it, it + date.end - date.start)) }
    DateControl(R.string.event_end, date.end, zone) { change(date.copy(end = it)) }
}

@Composable
internal fun EventScreen.Editor(info: EventInfo?) {
    val previous = info?.settings
    var title by rememberSaveable { mutableStateOf(previous?.title.orEmpty()) }
    var description by rememberSaveable { mutableStateOf(previous?.description.orEmpty()) }
    var capacity by rememberSaveable { mutableStateOf((previous?.capacity ?: 0).toString()) }
    val accountZone = dev.mycroblog.core.designsystem.LocalTimeZone.current.id
    var zone by rememberSaveable { mutableStateOf(previous?.timeZone ?: accountZone) }
    var audience by rememberSaveable { mutableStateOf(previous?.visibility ?: "public") }
    var disclosure by rememberSaveable { mutableStateOf(previous?.disclosure ?: "approved") }
    var board by rememberSaveable { mutableStateOf(previous?.writers ?: "coorganizers") }
    var approval by rememberSaveable { mutableStateOf(previous?.approval ?: "manual") }
    var venue by rememberSaveable { mutableStateOf(previous?.places?.venue.orEmpty()) }
    var address by rememberSaveable { mutableStateOf(previous?.places?.address.orEmpty()) }
    var map by rememberSaveable { mutableStateOf(previous?.places?.map.orEmpty()) }
    var linkName by rememberSaveable { mutableStateOf(previous?.places?.linkName.orEmpty()) }
    var link by rememberSaveable { mutableStateOf(previous?.places?.link.orEmpty()) }
    var voice by rememberSaveable { mutableStateOf(previous?.places?.speakers) }
    var poll by rememberSaveable { mutableStateOf(false) }
    var fix by rememberSaveable { mutableStateOf(info?.state != "unscheduled") }
    val initial = remember { info?.date ?: tomorrow() }
    var times by rememberSaveable { mutableStateOf(listOf(initial.start, initial.end)) }
    val dates = times.chunked(2).map { EventDate(it[0], it[1]) }.take(if (poll) 20 else 1)
    val place = EventPlaces(venue.trim(), address.trim(), map.trim(), linkName.trim(), link.trim(), voice)
    val settings =
        EventSettings(
            title.trim(),
            description,
            zone,
            capacity.toIntOrNull() ?: -1,
            audience,
            disclosure,
            board,
            approval,
            place,
        )
    val dateValid = !fix || (
        dates.distinct().size == dates.size && dates.all {
            (info?.state == "scheduled" && it == info.date) || it.valid(System.currentTimeMillis())
        }
        )
    val changed =
        info == null || settings != previous || (fix && (info.state == "unscheduled" || dates.first() != info.date))
    val validZone = runCatching { ZoneId.of(zone) }.isSuccess
    val valid =
        title.isNotBlank() && title.length <= 100 && description.length <= 3000 && settings.capacity in 0..10000 &&
            validZone && place.valid() && dateValid && changed
    if (info != null && (!info.manager || !info.active)) {
        Label(R.string.event_closed)
        return
    }
    Form {
        Field(R.string.event_title, title) { title = it }
        Field(R.string.event_description, description, true) { description = it }
        Field(R.string.event_zone, zone) { zone = it }
        if (!validZone) Text(stringResource(R.string.event_zone_hint))
        if (info == null) Toggle(R.string.event_unscheduled, poll) { poll = it }
        if (info?.state == "unscheduled") Toggle(R.string.event_fix, fix) { fix = it }
        if (fix) {
            for ((index, date) in dates.withIndex()) {
                DateEditor(date, zone) { next ->
                    times = times.toMutableList().apply {
                        set(index * 2, next.start)
                        set(index * 2 + 1, next.end)
                    }
                }
                if (poll && dates.size > 1) {
                    Option(R.string.event_remove) {
                        times = times.filterIndexed { i, _ -> i / 2 != index }
                    }
                }
            }
            if (!dateValid) Text(stringResource(R.string.event_dates_hint))
            if (poll && dates.size < 20) {
                Option(R.string.event_add_date) {
                    times = times + listOf(dates.last().start + DAY, dates.last().end + DAY)
                }
            }
        }
        Field(R.string.event_capacity, capacity) { capacity = it }
        if (info?.organizer != false) {
            Choices(R.string.event_visibility, visibility, audience) { audience = it }
            Choices(R.string.event_writers, writers, board) { board = it }
        }
        Choices(
            R.string.event_approval,
            mapOf("manual" to R.string.event_manual, "automatic" to R.string.event_automatic),
            approval,
        ) {
            approval =
                it
        }
        Choices(
            R.string.event_disclosure,
            mapOf(
                "approved" to R.string.event_approved,
                "viewers" to R.string.event_viewers,
            ),
            disclosure,
        ) { disclosure = it }
        Label(R.string.event_places)
        Field(R.string.event_venue, venue) { venue = it }
        Field(R.string.event_address, address, true) { address = it }
        Field(R.string.event_map, map) { map = it }
        Field(R.string.event_link_name, linkName) { linkName = it }
        Field(R.string.event_link, link) { link = it }
        if (!place.valid()) Text(stringResource(R.string.event_places_hint))
        Toggle(R.string.event_voice, voice != null) { voice = if (it) "manual" else null }
        if (voice != null) {
            Choices(
                R.string.event_speakers,
                mapOf(
                    "manual" to R.string.event_manual,
                    "everyone" to R.string.event_everyone,
                    "followers" to R.string.event_followers,
                    "following" to R.string.event_following,
                    "mutuals" to R.string.event_mutuals,
                ),
                voice,
            ) { voice = it }
        }
        Submit(if (info == null) R.string.event_create else R.string.event_save, ready && valid) {
            change(
                if (info ==
                    null
                ) {
                    EventChange.Create(settings, dates, poll)
                } else {
                    EventChange.Edit(info, settings, dates.first().takeIf { fix })
                },
            )
        }
    }
}

@Composable
internal fun EventScreen.Candidates(info: EventInfo) {
    val canVote = info.state == "unscheduled"
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    val zone = info.settings.timeZone
    var date by remember { mutableStateOf(tomorrow()) }
    Form {
        Text(info.settings.title, style = MaterialTheme.typography.titleLarge)
        if (page.loaded && page.dates.isEmpty()) Label(R.string.event_empty)
        for (candidate in page.dates) {
            if (candidate.confirmed) Label(R.string.event_confirmed)
            Text(candidate.date.label(zone))
            Text(stringResource(R.string.event_counts, candidate.yes, candidate.maybe, candidate.no))
            if (canVote) {
                Choices(R.string.event_vote, votes, candidate.vote, ready) {
                    change(EventChange.Vote(candidate.id, it))
                }
            }
            FlowRow {
                Option(R.string.event_ballots) { navigate(EventVotesKey(info.id, candidate.id)) }
                if (info.manager && canVote) {
                    Option(R.string.event_confirm, ready) { confirm = candidate.id }
                    if (page.dates.size >
                        1
                    ) {
                        Option(R.string.event_withdraw, ready) { change(EventChange.Withdraw(candidate.id)) }
                    }
                }
            }
            HorizontalDivider()
        }
        if (info.manager && canVote && page.dates.size < 20) {
            Label(R.string.event_add_date)
            DateEditor(date, zone) { date = it }
            Submit(
                R.string.event_add_date,
                ready && date.valid(System.currentTimeMillis()) && page.dates.none { it.date == date },
            ) {
                change(EventChange.AddDate(date))
            }
        }
    }
    page.dates.find { it.id == confirm }?.let { selected ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Label(R.string.event_confirm_title) },
            text = { Text(selected.date.label(zone)) },
            confirmButton = {
                Option(R.string.event_confirm, ready) {
                    confirm = null
                    change(EventChange.Confirm(selected.id))
                }
            },
            dismissButton = { Option(android.R.string.cancel) { confirm = null } },
        )
    }
}

internal fun parseMinutes(text: String): List<Int>? {
    if (text.isBlank()) return emptyList()
    val values = text.split(',').map { it.trim().toIntOrNull() ?: return null }
    return values.takeIf { it.size <= 3 && it.distinct().size == it.size && it.all { n -> n in 5..10080 } }
}

@Composable
internal fun EventScreen.Reminders(settings: EventReminderSettings) {
    var text by rememberSaveable { mutableStateOf(settings.minutes.joinToString(", ")) }
    val minutes = parseMinutes(text)
    Form {
        Text(stringResource(R.string.event_reminder_hint))
        if (settings.defaults) Label(R.string.event_defaults)
        Field(R.string.event_minutes, text) { text = it }
        Submit(R.string.event_save, ready && minutes != null) {
            change(EventChange.Reminders(EventReminderSettings(checkNotNull(minutes))))
        }
        Option(R.string.event_restore, ready) {
            change(EventChange.Reminders(EventReminderSettings(emptyList(), true)))
        }
    }
}

package dev.mycroblog.feature.events.impl

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.PickerField
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.designsystem.SearchField
import dev.mycroblog.core.model.EventDate
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

internal const val DAY = 86_400_000L
internal const val HOUR = 3_600_000L

internal fun EventDate.valid(now: Long): Boolean = start > now && start <= Instant.ofEpochMilli(
    now,
).atZone(ZoneId.of("UTC")).plusYears(1).toInstant().toEpochMilli() &&
    end > start && end - start <= 7 * DAY

internal fun tomorrow(): EventDate {
    val start = Instant.now().truncatedTo(ChronoUnit.HOURS).toEpochMilli() + DAY
    return EventDate(start, start + HOUR)
}

/** Where the clocks of a zone are, in the words of [locale], such as "Japan Standard Time". */
internal fun zoneName(zone: ZoneId, locale: Locale): String =
    zone.getDisplayName(TextStyle.FULL, locale).ifBlank { zone.id }

@Composable
internal fun EventDate.label(zone: String): String {
    val locale = LocalConfiguration.current.locales[0]
    val viewer = LocalTimeZone.current.toZoneId()
    return remember(this, zone, viewer, locale) { label(zone, viewer, locale) }
}

/**
 * The time as the viewer's clocks show it, and on a second line as those of the event do, when they differ.
 */
internal fun EventDate.label(zone: String, viewerZone: ZoneId, locale: Locale): String {
    val from = Instant.ofEpochMilli(start)
    val until = Instant.ofEpochMilli(end)
    val full = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    fun line(zone: ZoneId): String {
        val first = from.atZone(zone)
        val last = until.atZone(zone)
        val sameDay = first.toLocalDate() == last.toLocalDate()
        return full.format(first) + " – " + (if (sameDay) time else full).format(last)
    }
    val eventZone = runCatching { ZoneId.of(zone) }.getOrDefault(viewerZone)
    val same = listOf(from, until).all { eventZone.rules.getOffset(it) == viewerZone.rules.getOffset(it) }
    return if (same) {
        line(viewerZone)
    } else {
        line(viewerZone) + "\n" + line(eventZone) + " · " +
            zoneName(eventZone, locale)
    }
}

/** The start and the end of [date] by the clocks of [zone]. Moving the start moves the end with it. */
@Composable
internal fun DateFields(date: EventDate, zone: ZoneId, error: String?, change: (EventDate) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MomentField(R.string.event_start, R.string.event_start_time, date.start, zone) {
            change(EventDate(it, it + date.end - date.start))
        }
        MomentField(R.string.event_end, R.string.event_end_time, date.end, zone, error) { change(date.copy(end = it)) }
    }
}

private enum class Picker { DAY, TIME }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentField(
    dayLabel: Int,
    timeLabel: Int,
    value: Long,
    zone: ZoneId,
    error: String? = null,
    change: (Long) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val local = Instant.ofEpochMilli(value).atZone(zone)
    var open by rememberSaveable { mutableStateOf<Picker?>(null) }
    val close = { open = null }
    val cancel: @Composable () -> Unit = {
        TextButton(close) { Text(stringResource(android.R.string.cancel)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PickerField(
            stringResource(dayLabel),
            local.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
            Modifier.weight(3f),
            error,
        ) { open = Picker.DAY }
        PickerField(
            stringResource(timeLabel),
            local.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)),
            Modifier.weight(2f),
        ) { open = Picker.TIME }
    }
    when (open) {
        null -> Unit

        Picker.DAY -> {
            // The picker counts in the days of UTC.
            val state = rememberDatePickerState(
                initialSelectedDateMillis = local.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                selectableDates = remember(zone) { EventDays(LocalDate.now(zone)) },
            )
            DatePickerDialog(
                onDismissRequest = close,
                confirmButton = {
                    TextButton(enabled = state.selectedDateMillis != null, onClick = {
                        close()
                        state.selectedDateMillis?.let {
                            val day = LocalDate.ofEpochDay(it / DAY)
                            change(day.atTime(local.toLocalTime()).atZone(zone).toInstant().toEpochMilli())
                        }
                    }) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = cancel,
            ) { DatePicker(state) }
        }

        Picker.TIME -> {
            val state =
                rememberTimePickerState(local.hour, local.minute, DateFormat.is24HourFormat(LocalContext.current))
            TimePickerDialog(
                onDismissRequest = close,
                title = { Text(stringResource(timeLabel)) },
                confirmButton = {
                    TextButton({
                        close()
                        val time = local.toLocalDate().atTime(state.hour, state.minute)
                        change(time.atZone(zone).toInstant().toEpochMilli())
                    }) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = cancel,
            ) { TimePicker(state) }
        }
    }
}

/** An event starts within a year and lasts a week at most. */
@OptIn(ExperimentalMaterial3Api::class)
private class EventDays(private val today: LocalDate) : SelectableDates {
    private val last = today.plusYears(1).plusDays(7)

    override fun isSelectableDate(utcTimeMillis: Long) = LocalDate.ofEpochDay(utcTimeMillis / DAY) in today..last
    override fun isSelectableYear(year: Int) = year in today.year..last.year
}

/** A time zone as its place, its name and its present distance from UTC: "Tokyo · Japan Standard Time (GMT+09:00)". */
internal fun zoneLabel(id: String, locale: Locale, now: Instant = Instant.now()): String {
    val zone = runCatching { ZoneId.of(id) }.getOrNull() ?: return id
    val offset = zone.rules.getOffset(now).takeUnless { it == ZoneOffset.UTC }?.id.orEmpty()
    val place = id.substringAfterLast('/').replace('_', ' ')
    return "$place · ${zoneName(zone, locale)} (GMT$offset)"
}

/** The zones to choose from: [first], then the others by their label. A [query] matches the label and the ID. */
internal fun zoneChoices(query: String, first: List<String>, locale: Locale): List<Pair<String, String>> {
    val now = Instant.now()
    val term = query.trim()
    val preferred = first.distinct()
    val others = ZoneId.getAvailableZoneIds()
        .filter { it == "UTC" || ('/' in it && !it.startsWith("Etc/") && !it.startsWith("SystemV/")) } -
        preferred.toSet()
    return (
        preferred.map { it to zoneLabel(it, locale, now) } +
            others.map {
                it to zoneLabel(it, locale, now)
            }.sortedWith(compareBy(Collator.getInstance(locale)) { it.second })
        ).filter { (id, label) ->
        term.isEmpty() || label.contains(term, ignoreCase = true) ||
            id.contains(term.replace(' ', '_'), ignoreCase = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ZoneField(zone: String, change: (String) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val viewer = LocalTimeZone.current.id
    var open by rememberSaveable { mutableStateOf(false) }
    PickerField(stringResource(R.string.event_zone), remember(zone, locale) { zoneLabel(zone, locale) }) { open = true }
    if (!open) return
    var query by rememberSaveable { mutableStateOf("") }
    val zones = remember(query, zone, viewer, locale) { zoneChoices(query, listOf(zone, viewer), locale) }
    ModalBottomSheet({ open = false }) {
        SearchField(
            query,
            stringResource(R.string.event_zone_search),
            { query = it },
            Modifier.padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 320.dp)) {
            items(zones, key = { it.first }) { (id, label) ->
                RadioRow(label, id == zone, Modifier.padding(horizontal = 16.dp)) {
                    open = false
                    change(id)
                }
            }
            if (zones.isEmpty()) {
                item { Box(Modifier.padding(16.dp)) { Text(stringResource(R.string.event_zone_none)) } }
            }
        }
    }
}

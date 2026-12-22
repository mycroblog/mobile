package dev.mycroblog.feature.timeline.impl

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.model.PostingDefaults
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** The zone that the account schedules in, or that of the device when it does not know the account's. */
internal val PostingDefaults.scheduleZone: ZoneId
    get() = zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

/** The date and time of [time] in [zone], which it names only when it is not the zone of the [device]. */
internal fun scheduleTime(time: Long, zone: ZoneId, reader: Locale, device: ZoneId = ZoneId.systemDefault()): String {
    val moment = Instant.ofEpochMilli(time)
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(reader)
    val text = moment.atZone(zone).format(formatter)
    val same = zone.rules.getOffset(moment) == device.rules.getOffset(moment)
    return if (same) text else "$text (${zone.getDisplayName(TextStyle.FULL, reader)})"
}

/** The moment that a clock in [zone] shows [time] on [date], or null when it skips that time or [defaults] forbid it. */
internal fun PostingDefaults.scheduleMoment(date: LocalDate, time: LocalTime, zone: ZoneId, now: Long): Long? {
    val local = LocalDateTime.of(date, time)
    if (zone.rules.getValidOffsets(local).isEmpty()) return null
    return local.atZone(zone).toInstant().toEpochMilli().takeIf { canSchedule(it, now) }
}

@Composable
internal fun scheduleTime(time: Long, zone: ZoneId): String =
    scheduleTime(time, zone, LocalConfiguration.current.locales[0])

/** Asks for a date and then a time, and answers only with one that the server accepts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleDialog(defaults: PostingDefaults, current: Long?, choose: (Long) -> Unit, close: () -> Unit) {
    val zone = remember(defaults) { defaults.scheduleZone }
    val initial = remember(current, zone) {
        current?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() } ?: LocalDateTime.now(zone).plusHours(1)
    }
    var date by rememberSaveable { mutableStateOf<Long?>(null) }
    val days = rememberDatePickerState(
        // The picker counts in the days of UTC.
        initialSelectedDateMillis = initial.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = remember(defaults, zone) { ScheduleDates(defaults.maxDays, LocalDate.now(zone)) },
    )
    val clock = rememberTimePickerState(
        initial.hour,
        initial.minute,
        DateFormat.is24HourFormat(LocalContext.current),
    )
    val chosen = date
    if (chosen == null) {
        DatePickerDialog(
            onDismissRequest = close,
            confirmButton = {
                TextButton(enabled = days.selectedDateMillis != null, onClick = {
                    date = days.selectedDateMillis?.let { it / DAY }
                }) { Text(stringResource(R.string.compose_next)) }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
        ) { DatePicker(days) }
        return
    }
    val time = defaults.scheduleMoment(
        LocalDate.ofEpochDay(chosen),
        LocalTime.of(clock.hour, clock.minute),
        zone,
        System.currentTimeMillis(),
    )
    TimePickerDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.compose_schedule_time)) },
        confirmButton = {
            TextButton(enabled = time != null, onClick = {
                close()
                time?.let(choose)
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = { date = null }) { Text(stringResource(R.string.compose_previous)) } },
    ) {
        Column {
            TimePicker(clock)
            if (time == null) {
                Text(
                    stringResource(R.string.compose_invalid_time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (zone != ZoneId.systemDefault()) {
                Text(scheduleTime(time, zone), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private class ScheduleDates(private val maxDays: Int?, private val today: LocalDate) : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
        val day = LocalDate.ofEpochDay(utcTimeMillis / DAY)
        return day >= today && (maxDays == null || day <= today.plusDays(maxDays.toLong()))
    }

    override fun isSelectableYear(year: Int): Boolean =
        year >= today.year && (maxDays == null || year <= today.plusDays(maxDays.toLong()).year)
}

private const val DAY = 86_400_000L

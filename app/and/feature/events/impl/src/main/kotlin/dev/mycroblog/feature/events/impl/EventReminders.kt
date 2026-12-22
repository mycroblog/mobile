package dev.mycroblog.feature.events.impl

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.ChoiceField
import dev.mycroblog.core.designsystem.FailureState
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.LoadingState
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.designsystem.SwitchRow
import dev.mycroblog.core.model.EventReminderSettings

/** When the person is reminded of the events they go to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Reminders(model: RemindersViewModel, close: () -> Unit) {
    val base = model.base
    if (base != null) {
        RemindersForm(model, base, close)
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.event_reminders)) },
                navigationIcon = { NavigateUpButton(onClick = close) },
            )
        },
    ) { padding ->
        val failure = model.load.failure
        if (failure == null) {
            LoadingState(Modifier.padding(padding))
        } else {
            FailureState(failure, model::read, Modifier.padding(padding))
        }
    }
}

@Composable
private fun RemindersForm(model: RemindersViewModel, base: EventReminderSettings, close: () -> Unit) {
    var defaults by rememberSaveable { mutableStateOf(base.defaults) }
    var minutes by rememberSaveable { mutableStateOf(base.minutes) }
    val submission = model.submission
    val changed = defaults != base.defaults || (!defaults && minutes != base.minutes)
    FormScreen(
        title = stringResource(R.string.event_reminders),
        confirm = stringResource(R.string.event_save),
        changed = changed && submission.saved == null,
        canConfirm = changed,
        onConfirm = { model.save(EventReminderSettings(if (defaults) emptyList() else minutes, defaults)) },
        onClose = close,
        sending = submission.sending,
        failure = submission.failure,
    ) {
        Text(
            stringResource(R.string.event_reminder_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow(
            stringResource(R.string.event_defaults),
            defaults,
            { defaults = it },
            supporting = stringResource(R.string.event_defaults_hint),
        )
        if (defaults) return@FormScreen
        minutes.forEachIndexed { index, value ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChoiceField(
                    stringResource(R.string.event_reminder, index + 1),
                    reminderChoices(minutes, value),
                    value,
                    { before(it) },
                    { chosen -> minutes = minutes.map { if (it == value) chosen else it } },
                    Modifier.weight(1f),
                )
                IconButton({ minutes = minutes - value }) {
                    Icon(Icons.Outlined.Delete, stringResource(R.string.event_remove_reminder, index + 1))
                }
            }
        }
        if (minutes.isEmpty()) Text(stringResource(R.string.event_reminders_off))
        if (minutes.size < MAX_REMINDERS) {
            TextButton({ minutes = minutes + reminderChoices(minutes, null).first() }) {
                Icon(Icons.Filled.Add, null)
                Text(stringResource(R.string.event_add_reminder), Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** What one reminder can be set to: its [current] time and every preset that no other of [chosen] has. */
internal fun reminderChoices(chosen: List<Int>, current: Int?): List<Int> =
    (PRESETS.filter { it == current || it !in chosen } + listOfNotNull(current)).distinct().sorted()

/** So long before an event, in the largest unit that says it exactly. */
@Composable
private fun before(minutes: Int): String {
    val (unit, count) = when {
        minutes % WEEK == 0 -> R.plurals.event_weeks to minutes / WEEK
        minutes % MINUTES_OF_DAY == 0 -> R.plurals.event_days to minutes / MINUTES_OF_DAY
        minutes % MINUTES_OF_HOUR == 0 -> R.plurals.event_hours to minutes / MINUTES_OF_HOUR
        else -> R.plurals.event_minutes to minutes
    }
    return pluralStringResource(unit, count, count)
}

private const val MINUTES_OF_HOUR = 60
private const val MINUTES_OF_DAY = 24 * MINUTES_OF_HOUR
private const val WEEK = 7 * MINUTES_OF_DAY
private const val MAX_REMINDERS = 3
private val PRESETS = listOf(5, 15, 30, MINUTES_OF_HOUR, 3 * MINUTES_OF_HOUR, MINUTES_OF_DAY, WEEK)

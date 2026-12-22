package dev.mycroblog.feature.profile.impl

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.designsystem.FormDialog
import dev.mycroblog.core.designsystem.FormScreen
import dev.mycroblog.core.designsystem.LocalTimeZone
import dev.mycroblog.core.designsystem.RadioRow
import dev.mycroblog.core.designsystem.readerDate
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.FilterWord
import dev.mycroblog.core.social.CheckRow
import dev.mycroblog.core.social.SocialViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

private val targets = mapOf(
    "home" to R.string.community_home,
    "notifications" to R.string.community_alerts,
    "public" to R.string.community_public,
    "thread" to R.string.community_thread,
    "account" to R.string.community_profile,
)

/** Makes a keyword filter, or changes the [original]. It says at each field what the server would refuse. */
@Composable
internal fun FilterEditor(
    original: CommunityDetails.Filter?,
    model: SocialViewModel,
    close: () -> Unit,
    submit: (filter: CommunityDetails.Filter, form: String) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(original?.title.orEmpty()) }
    var hide by rememberSaveable { mutableStateOf(original?.hide == true) }
    var contexts by rememberSaveable { mutableStateOf(original?.contexts ?: targets.keys.toList()) }
    var words by rememberSaveable { mutableStateOf(original?.words?.map { it.text } ?: listOf("")) }
    var whole by rememberSaveable { mutableStateOf(original?.words?.map { it.whole } ?: listOf(false)) }
    var expires by rememberSaveable { mutableStateOf(original?.expires) }
    val form = rememberForm(model, "filter", close)
    val enabled = !form.sending
    val filter = CommunityDetails.Filter(
        title.trim(),
        hide,
        contexts,
        words.mapIndexed { index, text -> FilterWord(text.trim(), whole[index]) },
        expires,
    )
    val blank = CommunityDetails.Filter("", false, targets.keys.toList(), listOf(FilterWord("", false)), null)
    val changed = filter != (original?.copy(expired = false) ?: blank)
    val expired = expires?.let { it <= System.currentTimeMillis() } == true
    val valid = filter.title.length in 1..TITLE_MAX && contexts.isNotEmpty() && !expired &&
        filter.words.all { it.text.length in 1..WORD_MAX }
    FormDialog(form.close) {
        FormScreen(
            title = stringResource(if (original == null) R.string.community_add_filter else R.string.community_filter),
            confirm = stringResource(R.string.profile_save),
            changed = changed,
            canConfirm = valid && !model.writing,
            onConfirm = { submit(filter, form.name) },
            onClose = form.close,
            sending = form.sending,
            failure = form.failure,
        ) {
            LimitedField(title, { title = it }, R.string.community_title, TITLE_MAX, enabled)
            Words(words, whole, enabled) { texts, flags ->
                words = texts
                whole = flags
            }
            Column(Modifier.selectableGroup()) {
                Heading(R.string.community_action)
                RadioRow(stringResource(R.string.community_warn), !hide, enabled = enabled) { hide = false }
                RadioRow(stringResource(R.string.community_hide), hide, enabled = enabled) { hide = true }
            }
            Column {
                Heading(R.string.community_contexts)
                for ((key, label) in targets) {
                    CheckRow(key in contexts, enabled, { contexts = if (it) contexts + key else contexts - key }) {
                        Text(stringResource(label))
                    }
                }
                if (contexts.isEmpty()) Problem(R.string.community_no_context)
            }
            Expiry(expires, expired, enabled) { expires = it }
        }
    }
}

@Composable
private fun Heading(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.titleMedium)

@Composable
private fun Problem(text: Int) = Text(
    stringResource(text),
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodySmall,
)

/** A line that must hold something, up to [limit]. An empty one is an error once the reader has left text in it. */
@Composable
private fun LimitedField(
    value: String,
    change: (String) -> Unit,
    label: Int,
    limit: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    var touched by rememberSaveable { mutableStateOf(value.isNotEmpty()) }
    val length = value.trim().length
    val missing = touched && length == 0
    OutlinedTextField(
        value,
        {
            touched = true
            change(it)
        },
        modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(label)) },
        singleLine = true,
        isError = missing || length > limit,
        supportingText = {
            Text(
                if (missing) {
                    stringResource(R.string.community_required)
                } else {
                    stringResource(R.string.profile_count, length, limit)
                },
            )
        },
    )
}

@Composable
private fun Words(
    words: List<String>,
    whole: List<Boolean>,
    enabled: Boolean,
    change: (List<String>, List<Boolean>) -> Unit,
) {
    Column {
        Heading(R.string.community_keywords)
        words.forEachIndexed { index, word ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                LimitedField(
                    word,
                    { change(words.replace(index, it), whole) },
                    R.string.community_keyword,
                    WORD_MAX,
                    enabled,
                    Modifier.weight(1f),
                )
                if (words.size > 1) {
                    IconButton(enabled = enabled, onClick = { change(words.without(index), whole.without(index)) }) {
                        Icon(Icons.Outlined.Delete, stringResource(R.string.community_remove))
                    }
                }
            }
            CheckRow(whole[index], enabled, { change(words, whole.replace(index, it)) }) {
                Text(stringResource(R.string.community_whole))
            }
        }
        if (words.size < WORDS_MAX) {
            TextButton(onClick = { change(words + "", whole + false) }, enabled = enabled) {
                Icon(Icons.Filled.Add, null)
                Text(stringResource(R.string.community_more))
            }
        }
    }
}

private fun <T> List<T>.replace(index: Int, value: T) = mapIndexed { i, old -> if (i == index) value else old }
private fun <T> List<T>.without(index: Int) = filterIndexed { i, _ -> i != index }

@Composable
private fun Expiry(expires: Long?, expired: Boolean, enabled: Boolean, change: (Long?) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading(R.string.community_expires)
        Text(expires?.let { readerDate(it) } ?: stringResource(R.string.community_never))
        if (expired) Problem(R.string.community_expired_help)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { choosing = true }, enabled = enabled) {
                Text(stringResource(R.string.community_expiry))
            }
            if (expires != null) {
                TextButton(onClick = { change(null) }, enabled = enabled) {
                    Text(stringResource(R.string.community_never))
                }
            }
        }
    }
    if (choosing) {
        MomentPicker(expires, { choosing = false }) {
            choosing = false
            change(it)
        }
    }
}

/** Asks for a day from today on, and then for a time of that day, both in the reader's zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentPicker(initial: Long?, close: () -> Unit, choose: (Long) -> Unit) {
    val zone = LocalTimeZone.current.toZoneId()
    val now = Instant.now().atZone(zone)
    val start = initial?.let { Instant.ofEpochMilli(it).atZone(zone) }?.takeIf { it > now } ?: now.plusDays(1)
    var day by rememberSaveable { mutableStateOf<Long?>(null) }
    val today = now.toLocalDate()
    // The picker counts days in UTC, whatever the zone.
    val date = rememberDatePickerState(
        initialSelectedDateMillis = start.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcDay(utcTimeMillis) >= today
            override fun isSelectableYear(year: Int) = year >= today.year
        },
    )
    val time = rememberTimePickerState(start.hour, start.minute, DateFormat.is24HourFormat(LocalContext.current))
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
    }
    val chosen = day
    if (chosen == null) {
        DatePickerDialog(
            onDismissRequest = close,
            confirmButton = {
                TextButton(
                    onClick = { day = date.selectedDateMillis },
                    enabled = date.selectedDateMillis != null,
                ) { Text(stringResource(R.string.community_next)) }
            },
            dismissButton = cancel,
        ) { DatePicker(date) }
    } else {
        TimePickerDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.community_time)) },
            confirmButton = {
                TextButton(onClick = { choose(moment(utcDay(chosen), LocalTime.of(time.hour, time.minute), zone)) }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = cancel,
        ) { TimePicker(time) }
    }
}

private fun utcDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

private fun moment(day: LocalDate, time: LocalTime, zone: ZoneId) =
    day.atTime(time).atZone(zone).toInstant().toEpochMilli()

private const val TITLE_MAX = 50
private const val WORD_MAX = 100
private const val WORDS_MAX = 100

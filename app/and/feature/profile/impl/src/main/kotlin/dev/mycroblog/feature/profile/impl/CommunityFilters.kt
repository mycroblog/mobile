package dev.mycroblog.feature.profile.impl

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mycroblog.core.model.CommunityDetails
import dev.mycroblog.core.model.FilterWord
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val targets = mapOf(
    "home" to R.string.community_home,
    "notifications" to R.string.community_alerts,
    "public" to R.string.community_public,
    "thread" to R.string.community_thread,
    "account" to R.string.community_profile,
)

@Composable
internal fun FilterEditor(original: CommunityDetails.Filter?, close: (CommunityDetails.Filter?) -> Unit) {
    var title by rememberSaveable { mutableStateOf(original?.title.orEmpty()) }
    var hide by rememberSaveable { mutableStateOf(original?.hide == true) }
    var contexts by rememberSaveable { mutableStateOf(original?.contexts ?: targets.keys.toList()) }
    var words by rememberSaveable { mutableStateOf(original?.words?.map { it.text } ?: listOf("")) }
    var whole by rememberSaveable { mutableStateOf(original?.words?.map { it.whole } ?: listOf(false)) }
    var expires by rememberSaveable { mutableStateOf(original?.expires) }
    val context = LocalContext.current
    val valid = title.trim().length in 1..50 && contexts.isNotEmpty() && words.all { it.trim().length in 1..100 } &&
        (expires?.let { it > System.currentTimeMillis() } != false)
    AlertDialog(
        onDismissRequest = { close(null) },
        title = { Text(stringResource(R.string.community_filter)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, {
                    title = it
                }, singleLine = true, label = { Text(stringResource(R.string.community_title)) })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!hide, { hide = false }, label = { Text(stringResource(R.string.community_warn)) })
                    FilterChip(hide, { hide = true }, label = { Text(stringResource(R.string.community_hide)) })
                }
                Text(stringResource(R.string.community_contexts))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, label) in targets) {
                        FilterChip(key in contexts, {
                            contexts = if (key in contexts) contexts - key else contexts + key
                        }, label = { Text(stringResource(label)) })
                    }
                }
                for ((index, word) in words.withIndex()) {
                    OutlinedTextField(
                        word,
                        { s ->
                            words = words.toMutableList().apply { set(index, s) }
                        },
                        singleLine = true,
                        label = { Text(stringResource(R.string.community_keyword)) },
                    )
                    FlowRow {
                        FilterChip(
                            whole[index],
                            { whole = whole.toMutableList().apply { set(index, !whole[index]) } },
                            label = { Text(stringResource(R.string.community_whole)) },
                        )
                        if (words.size > 1) {
                            TextButton(onClick = {
                                whole = whole.filterIndexed { i, _ -> i != index }
                                words = words.filterIndexed { i, _ -> i != index }
                            }) { Text(stringResource(R.string.community_remove)) }
                        }
                    }
                }
                if (words.size <
                    100
                ) {
                    TextButton(onClick = {
                        words = words + ""
                        whole = whole + false
                    }) { Text(stringResource(R.string.community_more)) }
                }
                val picked = expires?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
                TextButton(onClick = {
                    val local = picked?.toLocalDateTime() ?: LocalDateTime.now().plusDays(1)
                    DatePickerDialog(context, { _, year, month, day ->
                        TimePickerDialog(context, { _, hour, minute ->
                            expires =
                                LocalDateTime.of(
                                    year,
                                    month + 1,
                                    day,
                                    hour,
                                    minute,
                                ).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        }, local.hour, local.minute, DateFormat.is24HourFormat(context)).show()
                    }, local.year, local.monthValue - 1, local.dayOfMonth).show()
                }) {
                    Text(
                        picked?.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
                            ?: stringResource(R.string.community_expiry),
                    )
                }
                if (expires != null) {
                    TextButton(onClick = {
                        expires = null
                    }) { Text(stringResource(R.string.community_never)) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                close(
                    CommunityDetails.Filter(
                        title.trim(),
                        hide,
                        contexts,
                        words.mapIndexed { i, text ->
                            FilterWord(text.trim(), whole[i])
                        },
                        expires,
                    ),
                )
            }) { Text(stringResource(R.string.profile_save)) }
        },
        dismissButton = { TextButton(onClick = { close(null) }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

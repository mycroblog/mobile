package dev.mycroblog.feature.timeline.impl

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.PostDraft
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
internal fun EmojiPicker(reader: dev.mycroblog.core.model.ReaderContext, enabled: Boolean, select: (String) -> Unit) {
    dev.mycroblog.core.social.EmojiPicker(reader, enabled, select)
}

@Composable
internal fun Recipients(model: ComposeViewModel, draft: PostDraft, enabled: Boolean) {
    var search by remember { mutableStateOf("") }
    val handles = directHandles(draft.text)
    FlowRow {
        for (who in handles) {
            TextButton(enabled = enabled, onClick = {
                val pattern = Regex("(?<![\\w@])" + Regex.escape(who) + "(?![A-Za-z0-9_@])")
                model.edit(draft.copy(text = draft.text.replace(pattern, "").trimStart()))
            }) { Text(stringResource(R.string.compose_remove_recipient, who)) }
        }
    }
    OutlinedTextField(
        search,
        { search = it },
        Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.compose_to)) },
    )
    TextButton(onClick = { model.search(search) }, enabled = enabled && search.isNotBlank()) {
        Text(stringResource(R.string.compose_find))
    }
    if (search.isNotBlank()) {
        model.matches?.let { accounts ->
            if (accounts.isEmpty()) Text(stringResource(R.string.compose_not_found))
            accounts.forEach { account ->
                val handle = account.handle ?: return@forEach
                TextButton(enabled = enabled && handle !in handles, onClick = {
                    model.edit(draft.copy(text = "$handle " + draft.text))
                    search = ""
                }) { Text(handle) }
            }
        }
    }
}

@Composable
internal fun Schedule(view: ComposeViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val zone = view.defaults.zone?.let { ZoneId.of(it) } ?: ZoneId.systemDefault()
    var invalid by remember { mutableStateOf(false) }
    TextButton(enabled = enabled, onClick = {
        val next = LocalDateTime.now(zone).plusHours(1)
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                val date = LocalDateTime.of(year, month + 1, day, hour, minute)
                val time = date.atZone(zone).toInstant().toEpochMilli()
                invalid =
                    zone.rules.getValidOffsets(date).isEmpty() ||
                    !view.defaults.canSchedule(time, System.currentTimeMillis())
                if (!invalid) view.saveRemote(after = DraftAction.Schedule(time))
            }, next.hour, next.minute, DateFormat.is24HourFormat(context)).show()
        }, next.year, next.monthValue - 1, next.dayOfMonth).show()
    }) { Text(stringResource(R.string.compose_schedule_zone, zone.id)) }
    if (invalid) Text(stringResource(R.string.compose_invalid_time), color = MaterialTheme.colorScheme.error)
}

package dev.mycroblog.feature.timeline.impl

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.designsystem.NavigateUpButton
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.DraftPage
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDraft
import dev.mycroblog.core.model.ServerDrafts
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
internal class DraftListModel @Inject constructor(val drafts: ServerDrafts) : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var failure by mutableStateOf(false)
        private set

    fun fetch(reader: ReaderContext, older: Boolean = false) = work { drafts.refresh(reader, older) }

    fun apply(reader: ReaderContext, id: String, action: DraftAction) = work {
        drafts.act(reader, id, action, UUID.randomUUID().toString())
        drafts.refresh(reader)
    }

    private fun work(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = false
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            } finally {
                busy = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DraftList(reader: ReaderContext, up: (() -> Unit)?, edit: (String) -> Unit) {
    val model = hiltViewModel<DraftListModel>()
    val page by remember(reader) { model.drafts.observe(reader) }.collectAsStateWithLifecycle(DraftPage())
    LaunchedEffect(reader) { model.fetch(reader) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.drafts_title_list)) },
            navigationIcon = { if (up != null) NavigateUpButton(onClick = up) },
            actions = {
                TextButton(enabled = !model.busy, onClick = {
                    model.fetch(reader)
                }) { Text(stringResource(R.string.drafts_refresh)) }
            },
        )
    }) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (model.failure) Text(stringResource(R.string.drafts_failed), color = MaterialTheme.colorScheme.error)
                if (page.loaded && page.rows.isEmpty()) Text(stringResource(R.string.drafts_empty))
            }
            items(page.rows, key = { it.id }) { item ->
                DraftRow(item, !model.busy, { edit(item.id) }) { action -> model.apply(reader, item.id, action) }
                HorizontalDivider()
            }
            if (page.more) {
                item {
                    TextButton(enabled = !model.busy, onClick = {
                        model.fetch(reader, true)
                    }) { Text(stringResource(R.string.drafts_more)) }
                }
            }
        }
    }
}

@Composable
private fun DraftRow(item: ServerDraft, enabled: Boolean, edit: () -> Unit, action: (DraftAction) -> Unit) {
    var publish by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current
    val date = item.scheduled ?: item.updated
    val zone = dev.mycroblog.core.designsystem.LocalTimeZone.current.toZoneId()
    val formatted = Instant.ofEpochMilli(
        date,
    ).atZone(zone).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
    Text(
        stringResource(
            if (item.scheduled ==
                null
            ) {
                R.string.drafts_updated
            } else {
                R.string.drafts_scheduled
            },
            "$formatted · ${zone.id}",
        ),
    )
    item.outcome?.let { Text(stringResource(R.string.drafts_result, it)) }
    val draft = item.draft
    draft.article?.let { Text(it.title, style = MaterialTheme.typography.titleMedium) }
    Text(draft.spoilerText.ifBlank { draft.text }, maxLines = 3)
    FlowRow {
        TextButton(enabled = enabled, onClick = edit) { Text(stringResource(R.string.drafts_edit)) }
        TextButton(enabled = enabled, onClick = { publish = true }) { Text(stringResource(R.string.drafts_publish)) }
        if (item.scheduled != null) {
            TextButton(enabled = enabled, onClick = { action(DraftAction.Schedule(null)) }) {
                Text(stringResource(R.string.drafts_unschedule))
            }
        }
        TextButton(enabled = enabled, onClick = {
            val initial =
                item.scheduled?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }
                    ?: LocalDateTime.now(zone).plusHours(1)
            DatePickerDialog(context, { _, year, month, day ->
                TimePickerDialog(context, { _, hour, minute ->
                    val time = LocalDateTime.of(
                        year,
                        month + 1,
                        day,
                        hour,
                        minute,
                    ).atZone(zone).toInstant().toEpochMilli()
                    action(DraftAction.Schedule(time))
                }, initial.hour, initial.minute, DateFormat.is24HourFormat(context)).show()
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
        }) {
            Text(stringResource(if (item.scheduled == null) R.string.drafts_schedule else R.string.drafts_reschedule))
        }
        TextButton(enabled = enabled, onClick = { publish = false }) { Text(stringResource(R.string.drafts_delete)) }
    }
    publish?.let { send ->
        AlertDialog(
            onDismissRequest = { publish = null },
            title = {
                Text(stringResource(if (send) R.string.drafts_confirm_publish else R.string.drafts_confirm_delete))
            },
            confirmButton = {
                TextButton(onClick = {
                    publish = null
                    action(if (send) DraftAction.Publish else DraftAction.Delete)
                }) {
                    Text(stringResource(if (send) R.string.drafts_publish else R.string.drafts_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { publish = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

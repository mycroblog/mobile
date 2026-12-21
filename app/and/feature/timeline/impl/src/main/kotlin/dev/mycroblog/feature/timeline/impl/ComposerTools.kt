package dev.mycroblog.feature.timeline.impl

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import coil3.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.PickerEmoji
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.ReaderContext
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

@HiltViewModel
internal class EmojiModel @Inject constructor(val source: ComposerSource) : ViewModel()

private val groups = listOf(
    0x1F600..0x1F64F,
    0x1F440..0x1F450,
    0x1F400..0x1F43F,
    0x1F32D..0x1F37F,
    0x1F380..0x1F3CA,
    0x1F680..0x1F6A5,
    0x1F490..0x1F4FF,
    0x1F900..0x1F9FF,
)
private val tones = listOf("", "🏻", "🏼", "🏽", "🏾", "🏿")
private val unicode = groups.flatMapIndexed { index, range ->
    range.filter(Character::isDefined).map { code ->
        PickerEmoji(
            String(Character.toChars(code)),
            "",
            groups[index].first.toString(),
            listOf(Character.getName(code).orEmpty()),
        )
    }
}

@Composable
internal fun EmojiPicker(reader: ReaderContext, enabled: Boolean, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, enabled = enabled) { Text(stringResource(R.string.compose_emoji)) }
    if (!open) return
    val model = hiltViewModel<EmojiModel>()
    var custom by remember(reader) { mutableStateOf<List<PickerEmoji>>(emptyList()) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf<String?>(null) }
    var tone by remember { mutableStateOf("") }
    LaunchedEffect(reader) {
        try {
            custom = model.source.emoji(reader)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val matches = remember(query, group, custom) {
        (custom + unicode).filter { item ->
            (group == null || item.category == group) &&
                (
                    item.code.contains(query, true) || item.aliases.any { it.contains(query, true) } ||
                        item.category?.contains(query, true) == true
                    )
        }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        text = {
            Column {
                OutlinedTextField(query, {
                    query = it
                    group = null
                }, Modifier.fillMaxWidth(), singleLine = true, label = {
                    Text(stringResource(R.string.compose_emoji_search))
                })
                if (failed) Text(stringResource(R.string.compose_emoji_failed))
                androidx.compose.foundation.lazy.LazyRow {
                    items(groups.size) { index ->
                        val code = groups[index].first
                        FilterChip(group == code.toString(), {
                            group = if (group == code.toString()) null else code.toString()
                        }, label = { Text(String(Character.toChars(code))) })
                    }
                    val categories = custom.mapNotNull { it.category }.distinct()
                    items(categories.size) { index ->
                        val category = categories[index]
                        FilterChip(group == category, {
                            group = if (group ==
                                category
                            ) {
                                null
                            } else {
                                category
                            }
                        }, label = { Text(category) })
                    }
                }
                androidx.compose.foundation.lazy.LazyRow {
                    items(tones.size) { index ->
                        FilterChip(tone == tones[index], { tone = tones[index] }, label = { Text("👍" + tones[index]) })
                    }
                }
                LazyVerticalGrid(columns = GridCells.Adaptive(52.dp), modifier = Modifier.heightIn(max = 300.dp)) {
                    items(matches) { item ->
                        val code = item.code.codePointAt(0)
                        val value = if (code in 0x1F442..0x1F450 ||
                            code in 0x1F64B..0x1F64F
                        ) {
                            item.code + tone
                        } else {
                            item.code
                        }
                        TextButton(onClick = {
                            open = false
                            select(value)
                        }) {
                            if (item.image.isEmpty()) {
                                Text(value, style = MaterialTheme.typography.titleLarge)
                            } else {
                                AsyncImage(item.image, value, Modifier.size(26.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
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

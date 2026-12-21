package dev.mycroblog.feature.events.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPoll
import dev.mycroblog.core.social.SocialPost
import dev.mycroblog.feature.events.api.EventKey
import dev.mycroblog.feature.events.api.EventPostKey
import dev.mycroblog.feature.timeline.api.MediaViewerKey
import dev.mycroblog.feature.timeline.api.ThreadKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun EventScreen.Board(info: EventInfo) {
    val id = info.id
    val queued by remember(id) {
        model.outbox.observe(reader).map { posts -> posts.filter { it.draft.eventId == id } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())
    var previous by remember { mutableStateOf(0) }
    LaunchedEffect(queued) {
        if (queued.size < previous) refresh()
        previous = queued.size
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Option(R.string.event_event) { navigate(EventKey(id)) }
            Text(info.settings.title, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.event_board_note))
            if (info.boardWritable) {
                Submit(R.string.event_post) { navigate(EventPostKey(id)) }
            } else {
                Label(R.string.event_closed)
            }
        }
        items(queued, key = { it.id }) { post ->
            Label(if (post.failure == null) R.string.event_sending else R.string.event_failed)
            Text(post.draft.text)
            post.reason?.let { Text(it) }
            if (post.failure != null) {
                FlowRow {
                    Option(R.string.event_retry, ready) { model.write { model.outbox.retry(reader, post.id) } }
                    Option(R.string.event_discard, ready) { model.write { model.outbox.discard(reader, post.id) } }
                }
            }
        }
        if (info.boardReadable) {
            items(page.posts, key = { it.id }) { item ->
                SocialPost(item, {
                    navigate(ThreadKey(reader, it))
                }, { post, index -> navigate(MediaViewerKey(reader, post, index)) })
                if (info.boardWritable) Option(R.string.event_reply) { navigate(EventPostKey(id, item.post.id)) }
            }
            item {
                if (page.loaded && page.posts.isEmpty() && !page.more) Text(stringResource(R.string.event_empty))
                More()
            }
        }
    }
}

internal fun EventPoll.valid(): Boolean = seconds in 300..2592000 && options.size in 2..4 &&
    options.all { it.isNotBlank() && it.length <= 50 } && options.map { it.trim() }.distinct().size == options.size

@Composable
internal fun EventScreen.Composer(info: EventInfo, reply: String?) {
    val key = "board:${info.id}:$reply"
    LaunchedEffect(key) { model.open(reader, key, info.id) }
    val draft = model.draft ?: return
    if (!info.boardWritable) {
        Label(R.string.event_closed)
        return
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.attach(reader, key, it.toString())
    }
    val poll = draft.poll
    Form {
        Text(info.settings.title, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.event_board_note))
        Field(R.string.event_text, draft.text, true) { model.edit(reader, key, draft.copy(text = it)) }
        Field(R.string.event_warning, draft.spoilerText) { model.edit(reader, key, draft.copy(spoilerText = it)) }
        Field(R.string.event_language, draft.language) { model.edit(reader, key, draft.copy(language = it)) }
        if (poll == null) {
            Option(R.string.event_attach, ready && draft.media.size < 4) {
                picker.launch(arrayOf("image/*", "video/*", "audio/*"))
            }
            draft.media.forEachIndexed { index, media ->
                Text(media.mimeType)
                Field(R.string.event_alt, media.description, true) { text ->
                    model.edit(
                        reader,
                        key,
                        draft.copy(
                            media = draft.media.toMutableList().apply {
                                set(index, media.copy(description = text))
                            },
                        ),
                    )
                }
                Option(R.string.event_remove, ready) {
                    model.edit(reader, key, draft.copy(media = draft.media - media))
                }
            }
            if (draft.media.isNotEmpty()) {
                Toggle(R.string.event_sensitive, draft.sensitive) {
                    model.edit(reader, key, draft.copy(sensitive = it))
                }
            }
        }
        if (draft.media.isEmpty()) {
            Toggle(R.string.event_poll, poll != null) {
                model.edit(
                    reader,
                    key,
                    draft.copy(poll = if (it) EventPoll(listOf("", ""), 86400, false, false) else null),
                )
            }
        }
        if (poll != null) PollEditor(poll) { model.edit(reader, key, draft.copy(poll = it)) }
        FlowRow {
            Submit(
                if (reply ==
                    null
                ) {
                    R.string.event_post
                } else {
                    R.string.event_reply
                },
                ready && (draft.text.isNotBlank() || draft.media.isNotEmpty()) && poll?.valid() != false,
            ) {
                model.close(reader, key, reply, true)
            }
            Option(R.string.event_discard, ready) { model.close(reader, key, reply, false) }
        }
    }
}

@Composable
private fun PollEditor(poll: EventPoll, update: (EventPoll) -> Unit) {
    poll.options.forEachIndexed { index, option ->
        Field(R.string.event_option, option) { value ->
            update(poll.copy(options = poll.options.toMutableList().apply { set(index, value) }))
        }
    }
    FlowRow {
        if (poll.options.size < 4) Option(R.string.event_add_option) { update(poll.copy(options = poll.options + "")) }
        if (poll.options.size > 2) {
            Option(R.string.event_remove) {
                update(poll.copy(options = poll.options.dropLast(1)))
            }
        }
    }
    Field(R.string.event_seconds, poll.seconds.takeIf { it > 0 }?.toString().orEmpty()) {
        update(poll.copy(seconds = it.toIntOrNull() ?: 0))
    }
    Toggle(R.string.event_multiple, poll.multiple) { update(poll.copy(multiple = it)) }
    Toggle(R.string.event_hide_totals, poll.hideTotals) { update(poll.copy(hideTotals = it)) }
}

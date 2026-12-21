package dev.mycroblog.feature.events.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.Events
import dev.mycroblog.core.model.PostDraft
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@HiltViewModel
internal class EventViewModel @Inject constructor(val events: Events, val socials: Socials, val outbox: PostOutbox) :
    ViewModel() {
    private var request: Job? = null
    var loading by mutableStateOf(false)
        private set
    var writing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set
    var saved by mutableStateOf<String?>(null)
        private set
    private var retry: Pair<EventChange, String>? = null

    fun load(reader: ReaderContext, feed: EventFeed, older: Boolean = false) {
        request?.cancel()
        loading = true
        failure = null
        request = viewModelScope.launch {
            val id = feed.eventId
            val detail = if (id != null && feed.section != EventSection.DETAILS && !older) {
                events.load(reader, EventFeed(EventSection.DETAILS, id))
            } else {
                null
            }
            val result = if (detail is TimelineLoad.Failed) detail else events.load(reader, feed, older)
            failure = (result as? TimelineLoad.Failed)?.failure
            loading = false
        }
    }

    fun change(reader: ReaderContext, feed: EventFeed, action: EventChange) = write {
        val token = retry?.takeIf { it.first == action }?.second ?: UUID.randomUUID().toString()
        retry = action to token
        val result = events.change(reader, feed.eventId, action, token)
        failure = (result.outcome as? TimelineLoad.Failed)?.failure
        if (failure == null) {
            retry = null
            when (action) {
                is EventChange.Create, is EventChange.Edit -> saved = result.id
                is EventChange.Reminders -> saved = ""
                else -> if (feed.section != EventSection.DETAILS) load(reader, feed)
            }
        }
    }

    private val writes = Mutex()
    var draft by mutableStateOf<PostDraft?>(null)
        private set

    fun open(reader: ReaderContext, key: String, id: String) = write {
        if (draft == null) draft = outbox.load(reader, key) ?: PostDraft(eventId = id)
    }

    fun edit(reader: ReaderContext, key: String, value: PostDraft) {
        if (writing || saved != null) return
        draft = value
        viewModelScope.launch { attempt { outbox.save(reader, key, value) } }
    }

    fun attach(reader: ReaderContext, key: String, uri: String) = write {
        val old = checkNotNull(draft)
        if (old.media.size >= 4) return@write
        val next = old.copy(media = old.media + outbox.importMedia(reader, uri))
        outbox.save(reader, key, next)
        draft = next
    }

    fun close(reader: ReaderContext, key: String, reply: String?, send: Boolean) = write {
        if (send) outbox.enqueue(reader, reply, checkNotNull(draft), key) else outbox.discardDraft(reader, key)
        saved = ""
    }

    private suspend fun attempt(action: suspend () -> Unit) {
        try {
            writes.withLock { action() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = TimelineFailure.Unexpected
        }
    }

    fun write(action: suspend () -> Unit) {
        if (writing || saved != null) return
        writing = true
        failure = null
        viewModelScope.launch {
            try {
                attempt(action)
            } finally {
                writing = false
            }
        }
    }
}

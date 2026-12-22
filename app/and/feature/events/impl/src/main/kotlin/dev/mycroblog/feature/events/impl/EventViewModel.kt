package dev.mycroblog.feature.events.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.EventChange
import dev.mycroblog.core.model.EventDate
import dev.mycroblog.core.model.EventFeed
import dev.mycroblog.core.model.EventInfo
import dev.mycroblog.core.model.EventPage
import dev.mycroblog.core.model.EventReminderSettings
import dev.mycroblog.core.model.EventSection
import dev.mycroblog.core.model.EventSettings
import dev.mycroblog.core.model.Events
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.OutgoingPost
import dev.mycroblog.core.model.PostOutbox
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.FeedLoad
import dev.mycroblog.core.social.Writes
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** The feeds a screen of an event shows, and the changes made there with one tap. */
@HiltViewModel(assistedFactory = EventViewModel.Factory::class)
internal class EventViewModel @AssistedInject constructor(
    @Assisted val context: ReaderContext,
    private val events: Events,
    private val outbox: PostOutbox,
    private val writes: Writes,
    private val lists: OpenLists = OpenLists(),
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext): EventViewModel
    }

    private val loads = mutableMapOf<EventFeed, FeedLoad>()

    /** The names of the changes on their way. */
    var pending by mutableStateOf(emptySet<String>())
        private set

    /** Why the calendar file could not be stored, until it is told. */
    var failure by mutableStateOf<TimelineFailure?>(null)

    /** Why the change that the open form sent failed. */
    var formFailure by mutableStateOf<TimelineFailure?>(null)
        private set
    private var closed = false

    /** The changes whose answer did not come, with the key that lets the server recognize them. */
    private val unanswered = mutableMapOf<EventChange, String>()

    /** The calendar file of an event, once it is downloaded and until it is stored. */
    var calendar by mutableStateOf<String?>(null)

    private val pages = mutableMapOf<EventFeed, StateFlow<EventPage?>>()

    /** What the store holds of [feed], or null until it was read; it outlives the screen being covered or turned. */
    fun observe(feed: EventFeed): StateFlow<EventPage?> = pages.getOrPut(feed) {
        addCloseable(lists.open(context, feed.key))
        events.observe(context, feed).held(null)
    }

    private fun <T> Flow<T>.held(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), initial)

    fun load(feed: EventFeed) = loads.getOrPut(feed) { FeedLoad(viewModelScope) }

    fun refresh(feed: EventFeed, pulled: Boolean = true) = load(feed).refresh(pulled) {
        val id = feed.eventId
        // What a screen of an event offers depends on the event itself.
        val event = if (id != null && feed.section != EventSection.DETAILS) {
            events.load(context, EventFeed(EventSection.DETAILS, id))
        } else {
            TimelineLoad.Loaded
        }
        if (event is TimelineLoad.Failed) event else events.load(context, feed)
    }

    fun loadOlder(feed: EventFeed) = load(feed).older { events.load(context, feed, older = true) }

    /**
     * Makes [action], and reads [feed] again when it holds more than the event. The app tells why it failed, or the
     * form that gives [saved] does while it is open.
     */
    fun change(feed: EventFeed, name: String, action: EventChange, saved: (() -> Unit)? = null) {
        formFailure = null
        val target = feed.eventId.orEmpty() to name
        write(name, target, action, {
            val key = unanswered.getOrPut(action) { UUID.randomUUID().toString() }
            events.change(context, feed.eventId, action, key).outcome
        }) { failure ->
            when {
                failure == null -> {
                    unanswered -= action
                    if (feed.section != EventSection.DETAILS) refresh(feed, pulled = false)
                    saved?.invoke()
                }

                saved != null && !closed -> formFailure = failure

                else -> writes.tell(context, target, failure) { change(feed, name, action) }
            }
        }
    }

    fun formClosed() {
        formFailure = null
    }

    override fun onCleared() {
        closed = true
    }

    private fun write(
        name: String,
        target: Any,
        change: Any,
        send: suspend () -> TimelineLoad,
        done: (TimelineFailure?) -> Unit,
    ) {
        pending += name
        writes.send(context, target, change, send) { failure ->
            if (!writes.sending(context, target)) pending -= name
            done(failure)
        }
    }

    fun downloadCalendar(id: String) = run("calendar") {
        calendar = events.calendar(context, id)
        if (calendar == null) failure = TimelineFailure.NoAnswer
    }

    /** Runs [write], which stores the downloaded calendar file. */
    fun storeCalendar(write: suspend (String) -> Unit) = run("calendar") {
        write(checkNotNull(calendar))
        calendar = null
    }

    private val queues = mutableMapOf<String, StateFlow<List<OutgoingPost>>>()

    fun waiting(event: String): StateFlow<List<OutgoingPost>> = queues.getOrPut(event) {
        outbox.observe(context).map { posts -> posts.filter { it.draft.eventId == event } }.held(emptyList())
    }

    fun retry(post: OutgoingPost) = queue(post.id, "retry") { outbox.retry(context, post.id) }
    fun cancel(post: OutgoingPost) = queue(post.id, "cancel") { outbox.cancel(context, post.id) }
    fun discard(post: String) = queue(post, "discard") { outbox.discard(context, post) }

    private fun queue(post: String, change: String, block: suspend () -> Unit): Unit = write(
        post,
        post,
        change,
        {
            block()
            TimelineLoad.Loaded
        },
    ) { failure -> if (failure != null) writes.tell(context, post, failure) { queue(post, change, block) } }

    private fun run(name: String, block: suspend () -> Unit) {
        if (name in pending) return
        pending += name
        failure = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = TimelineFailure.Unexpected
            } finally {
                pending -= name
            }
        }
    }
}

private const val STOP_MILLIS = 5_000L

/** A form on its way to the server. The same content sent again is recognized by the server. */
internal class Submission(
    private val context: ReaderContext,
    private val events: Events,
    private val writes: Writes,
    private val state: SavedStateHandle,
) {
    private var closed = false
    var sending by mutableStateOf(false)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** The event the server answered with, or an empty text for what is no event. */
    var saved by mutableStateOf<String?>(null)
        private set

    fun send(id: String?, change: EventChange) {
        if (sending || saved != null) return
        sending = true
        failure = null
        val content = change.toString()
        val key = state.get<String>(KEY)?.takeIf { state.get<String>(CONTENT) == content }
            ?: UUID.randomUUID().toString()
        state[KEY] = key
        state[CONTENT] = content
        var answer: String? = null
        writes.send(context, "event form" to id, change, {
            val result = events.change(context, id, change, key)
            answer = result.id
            result.outcome
        }) { refused ->
            sending = false
            when {
                refused == null -> saved = answer.orEmpty()
                closed -> writes.tell(context, "event form" to id, refused) { send(id, change) }
                else -> failure = refused
            }
        }
    }

    /** The form is gone, and the app tells what becomes of the change it sent. */
    fun close() {
        closed = true
    }

    private companion object {
        const val KEY = "requestKey"
        const val CONTENT = "requestContent"
    }
}

/** What the event [EventInfo.id] was when its form opened, and whether someone changed it since. */
@HiltViewModel(assistedFactory = EventEditorViewModel.Factory::class)
internal class EventEditorViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    @Assisted private val id: String?,
    private val events: Events,
    private val state: SavedStateHandle,
    writes: Writes,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext, id: String?): EventEditorViewModel
    }

    /**
     * The event the form was filled in from. It stays what it was while the event changes elsewhere, so that only what
     * the person changed is sent.
     */
    var base by mutableStateOf(state.get<String>(BASE)?.let { Json.decodeFromString(EventInfo.serializer(), it) })
        private set

    /** The event as someone else left it since. */
    var newer by mutableStateOf<EventInfo?>(null)
        private set

    /** Which form this is: a new one starts from the event as it is now. */
    var form by mutableIntStateOf(state[FORM] ?: 0)
        private set
    val load = FeedLoad(viewModelScope)
    val submission = Submission(context, events, writes, state)

    init {
        if (id != null && base == null) read()
    }

    override fun onCleared() = submission.close()

    fun read() = load.refresh(pulled = false) {
        val (outcome, event) = fetch()
        if (event != null) start(event)
        outcome
    }

    /** Looks whether the event changed while the form was out of sight. */
    fun check() {
        val from = base ?: return
        if (submission.sending) return
        viewModelScope.launch {
            val event = fetch().second ?: return@launch
            newer = event.takeUnless { it.sameForm(from) }
        }
    }

    fun reload() {
        newer?.let(::start)
        newer = null
    }

    fun create(settings: EventSettings, dates: List<EventDate>, poll: Boolean) =
        submission.send(null, EventChange.Create(settings, dates, poll))

    fun save(settings: EventSettings, date: EventDate?) =
        submission.send(id, EventChange.Edit(checkNotNull(base), settings, date))

    private suspend fun fetch(): Pair<TimelineLoad, EventInfo?> {
        val feed = EventFeed(EventSection.DETAILS, id)
        val outcome = events.load(context, feed)
        return outcome to if (outcome is TimelineLoad.Failed) {
            null
        } else {
            events.observe(context, feed).first { it.loaded }.events.firstOrNull()
        }
    }

    private fun start(event: EventInfo) {
        base = event
        form++
        state[BASE] = Json.encodeToString(EventInfo.serializer(), event)
        state[FORM] = form
    }

    private fun EventInfo.sameForm(other: EventInfo) =
        settings == other.settings && date == other.date && state == other.state && manager == other.manager

    private companion object {
        const val BASE = "base"
        const val FORM = "form"
    }
}

@HiltViewModel(assistedFactory = RemindersViewModel.Factory::class)
internal class RemindersViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    private val events: Events,
    state: SavedStateHandle,
    writes: Writes,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext): RemindersViewModel
    }

    /** The reminders as the server had them when the form opened. */
    var base by mutableStateOf<EventReminderSettings?>(null)
        private set
    val load = FeedLoad(viewModelScope)
    val submission = Submission(context, events, writes, state)

    init {
        read()
    }

    override fun onCleared() = submission.close()

    fun read() = load.refresh(pulled = false) {
        val feed = EventFeed(EventSection.REMINDERS)
        val outcome = events.load(context, feed)
        if (outcome !is TimelineLoad.Failed) base = events.observe(context, feed).first { it.loaded }.reminders
        outcome
    }

    fun save(settings: EventReminderSettings) = submission.send(null, EventChange.Reminders(settings))
}

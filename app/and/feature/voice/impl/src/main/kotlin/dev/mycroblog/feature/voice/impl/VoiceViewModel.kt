package dev.mycroblog.feature.voice.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomInvitations
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.RoomQuery
import dev.mycroblog.core.model.RoomView
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.social.FeedLoad
import dev.mycroblog.core.social.Writes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Runs [request], and gives why it failed. */
private suspend fun attempt(request: suspend () -> Unit): TimelineFailure? = try {
    request()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    (e as? VoiceFailure)?.failure ?: TimelineFailure.Unexpected
}

private suspend fun outcome(request: suspend () -> Unit): TimelineLoad =
    attempt(request)?.let { TimelineLoad.Failed(it) } ?: TimelineLoad.Loaded

/** The changes of the room [id]: they run beside each other, each of them once at a time, and end on their own. */
internal class Changes(private val context: ReaderContext, private val id: String, private val writes: Writes) {
    private var closed = false
    var pending by mutableStateOf(emptySet<String>())
        private set

    /** Why the last change failed, until it is told. */
    var failure by mutableStateOf<TimelineFailure?>(null)

    fun run(name: String, change: suspend () -> Unit) {
        val target = id to name
        pending += name
        failure = null
        writes.send(context, target, name, { outcome(change) }) { failed ->
            pending -= name
            when {
                failed == null -> Unit
                closed -> writes.tell(context, target, failed) { run(name, change) }
                else -> failure = failed
            }
        }
    }

    /** The screen is gone, and the app tells what fails. */
    fun close() {
        closed = true
    }
}

@HiltViewModel(assistedFactory = VoiceLobbyViewModel.Factory::class)
internal class VoiceLobbyViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    private val api: VoiceRooms,
    val active: ActiveVoice,
    private val saved: SavedStateHandle,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext): VoiceLobbyViewModel
    }

    var query by mutableStateOf(RoomQuery(saved["history"] ?: false, saved["tag"] ?: ""))
        private set

    /** The rooms of the present [query], or null until they were read once. */
    var page by mutableStateOf<RoomPage?>(null)
        private set
    private var watching: Job? = null
    val load = FeedLoad(viewModelScope)

    init {
        watch()
    }

    private fun watch() {
        watching?.cancel()
        page = null
        watching = viewModelScope.launch { api.list(context, query).collect { page = it } }
    }

    fun show(next: RoomQuery) {
        if (next == query) return
        query = next
        saved["history"] = next.history
        saved["tag"] = next.tag
        watch()
        refresh(pulled = false)
    }

    fun refresh(pulled: Boolean = true) {
        val asked = query
        load.refresh(pulled) { outcome { api.load(context, asked) } }
    }

    fun loadOlder() {
        val asked = query
        if (page?.next != null) load.older { outcome { api.load(context, asked, older = true) } }
    }
}

/** One room, seen from outside or from within the call. */
@HiltViewModel(assistedFactory = VoiceRoomViewModel.Factory::class)
class VoiceRoomViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    @Assisted val id: String,
    private val api: VoiceRooms,
    val active: ActiveVoice,
    writes: Writes,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext, id: String): VoiceRoomViewModel
    }

    private var preview by mutableStateOf<RoomView?>(null)

    /** What the server tells of a room that this account may not see, or that has ended. */
    val summary: RoomEntry? get() = preview?.summary
    private var held by mutableStateOf<VoiceSession?>(null)

    /** The call in this room; it stays here after it ended, to tell how. */
    val session: VoiceSession? get() = active.current?.takeIf(::here) ?: held?.takeIf(::here)
    val joined get() = session?.joined == true
    val room get() = session?.takeIf { it.joined }?.room ?: preview?.room
    val load = FeedLoad(viewModelScope)
    internal val changes = Changes(context, id, writes)

    override fun onCleared() = changes.close()

    private fun here(call: VoiceSession) = call.context == context && (call.room?.id ?: call.target) == id

    /** Keeps the call of this room, so that its end is known. */
    fun attach() {
        active.current?.takeIf(::here)?.let { held = it }
    }

    init {
        viewModelScope.launch { api.room(context, id).collect { preview = it } }
    }

    fun refresh(pulled: Boolean = true) = load.refresh(pulled) { outcome { api.loadRoom(context, id) } }

    fun join() {
        if (active.current == null) held = active.start(context, id, null)
    }

    /** Leaves the room of [previous] for this one. */
    fun move(previous: String) {
        val call = active.current ?: return
        if (call.context == context && call.move(previous, id)) held = call
    }

    fun act(action: RoomAction, value: String = "") = changes.run("$action:$value") {
        if (action == RoomAction.LISTEN) session?.silence()
        val call = session
        val asked = call?.states ?: 0
        val updated = api.act(context, id, action, value)
        when {
            action == RoomAction.END -> session?.finish(false, RoomExit.LEFT)
            updated != null -> call?.take(updated, asked)
        }
    }

    /** Whether the press that makes the person a speaker is on its way. */
    val startingToSpeak get() = SPEAKING in changes.pending

    /** Makes the person a speaker and, with the permission to [record], turns the microphone on. */
    fun speak(record: Boolean) {
        val call = session?.takeIf { it.joined } ?: return
        val token = call.session
        changes.run(SPEAKING) { if (call.session == token) call.speak(record) }
    }

    fun handOverAndLeave(next: String) = changes.run("leave") { session?.handOverAndLeave(next) }
}

private const val SPEAKING = "speak"

/** Who may enter a room besides those its visibility lets in. */
@HiltViewModel(assistedFactory = VoiceInvitationsViewModel.Factory::class)
internal class VoiceInvitationsViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    @Assisted private val id: String,
    private val api: VoiceRooms,
    writes: Writes,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext, id: String): VoiceInvitationsViewModel
    }

    var page by mutableStateOf<RoomInvitations?>(null)
        private set
    val load = FeedLoad(viewModelScope)
    val changes = Changes(context, id, writes)

    init {
        viewModelScope.launch { api.invitations(context, id).collect { page = it } }
        refresh(pulled = false)
    }

    override fun onCleared() = changes.close()

    fun refresh(pulled: Boolean = true) = load.refresh(pulled) { outcome { api.loadInvitations(context, id) } }

    fun loadOlder() {
        if (page?.next != null) load.older { outcome { api.loadInvitations(context, id, older = true) } }
    }

    fun invite(person: Account, speaker: Boolean) = changes.run(person.id) {
        api.act(context, id, if (speaker) RoomAction.INVITE_SPEAKER else RoomAction.INVITE, person.id)
    }

    fun revoke(person: String) = changes.run(person) { api.act(context, id, RoomAction.UNINVITE, person) }
}

/** The form of a new room, or of the settings of [id]. */
@HiltViewModel(assistedFactory = VoiceEditorViewModel.Factory::class)
internal class VoiceEditorViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    @Assisted private val id: String?,
    private val api: VoiceRooms,
    private val active: ActiveVoice,
    private val composer: ComposerSource,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext, id: String?): VoiceEditorViewModel
    }

    /** The settings as the server had them when the form opened: what the changes are told from. */
    var original by mutableStateOf<VoiceSettings?>(null)
        private set
    val load = FeedLoad(viewModelScope)

    /** The language of the post about a new room, until the person chooses another. */
    var postLanguage by mutableStateOf("")
        private set
    private var opening by mutableStateOf<VoiceSession?>(null)
    private var saving by mutableStateOf(false)
    private var refused by mutableStateOf<TimelineFailure?>(null)
    var saved by mutableStateOf(false)
        private set

    val sending get() = saving || opening?.starting == true

    /** Opening a room joins it, which no other call may be in the way of. */
    val free get() = id != null || active.current == null

    /** Opening a room joins it, so a refusal is told by the call. */
    val failure get() = refused ?: opening?.takeIf { it.closed }?.failure

    /** The new room, once the server has opened it. */
    val opened get() = opening?.takeIf { it.joined }?.room?.id

    init {
        if (id != null) read() else readLanguage()
    }

    private fun readLanguage() = viewModelScope.launch {
        postLanguage = composer.cached(context).language
        try {
            postLanguage = composer.defaults(context).language
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The defaults observed last stay.
        }
    }

    fun read() {
        if (id != null) {
            load.refresh(pulled = false) {
                outcome {
                    api.loadRoom(context, id)
                    val view = api.room(context, id).filterNotNull().first()
                    original = view.room?.settings ?: throw VoiceFailure(TimelineFailure.Unexpected)
                }
            }
        }
    }

    fun submit(settings: VoiceSettings) {
        if (sending) return
        refused = null
        if (id == null) {
            if (active.current == null) opening = active.start(context, null, settings)
            return
        }
        saving = true
        viewModelScope.launch {
            try {
                refused = attempt { api.edit(context, id, checkNotNull(original), settings) }
                saved = refused == null
            } finally {
                saving = false
            }
        }
    }
}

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
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomEntry
import dev.mycroblog.core.model.RoomExit
import dev.mycroblog.core.model.RoomInvitation
import dev.mycroblog.core.model.RoomInvitations
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import dev.mycroblog.core.social.FeedLoad
import dev.mycroblog.core.social.Writes
import kotlinx.coroutines.CancellationException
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

/** What the lobby lists: the open rooms, narrowed to a hashtag, or the rooms this account was in. */
internal data class RoomQuery(val history: Boolean = false, val tag: String = "")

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

    /** The rooms of the present [query], or null until they are read. */
    var page by mutableStateOf<RoomPage?>(null)
        private set
    val load = FeedLoad(viewModelScope)

    fun show(next: RoomQuery) {
        if (next == query) return
        query = next
        saved["history"] = next.history
        saved["tag"] = next.tag
        page = null
        refresh(pulled = false)
    }

    fun refresh(pulled: Boolean = true) = load.refresh(pulled) {
        val asked = query
        outcome {
            val newest = api.list(context, asked.history, asked.tag, null)
            val old = page
            val overlap = old?.entries?.indexOfLast { room -> newest.entries.any { it.id == room.id } } ?: -1
            page = if (old == null || overlap < 0 || newest.next == null) {
                newest
            } else {
                RoomPage((newest.entries + old.entries.drop(overlap + 1)).distinctBy { it.id }, old.next)
            }
        }
    }

    fun loadOlder() {
        val old = page ?: return
        val cursor = old.next ?: return
        load.older {
            outcome {
                val older = api.list(context, query.history, query.tag, cursor)
                page = RoomPage((old.entries + older.entries).distinctBy { it.id }, older.next)
            }
        }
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

    private var preview by mutableStateOf<Room?>(null)

    /** What the server tells of a room that this account may not see, or that has ended. */
    var summary by mutableStateOf<RoomEntry?>(null)
        private set
    private var held by mutableStateOf<VoiceSession?>(null)

    /** The call in this room; it stays here after it ended, to tell how. */
    val session: VoiceSession? get() = active.current?.takeIf(::here) ?: held?.takeIf(::here)
    val joined get() = session?.joined == true
    val room get() = session?.takeIf { it.joined }?.room ?: preview
    val load = FeedLoad(viewModelScope)
    internal val changes = Changes(context, id, writes)

    override fun onCleared() = changes.close()

    private fun here(call: VoiceSession) = call.context == context && (call.room?.id ?: call.target) == id

    /** Keeps the call of this room, so that its end is known. */
    fun attach() {
        active.current?.takeIf(::here)?.let { held = it }
    }

    fun refresh(pulled: Boolean = true) = load.refresh(pulled) {
        outcome {
            try {
                preview = api.room(context, id)
                summary = null
            } catch (error: VoiceFailure) {
                if (error.status !in HIDDEN) throw error
                summary = api.summary(context, id)
                preview = null
            }
        }
    }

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
        val updated = api.act(context, id, action, value)
        when {
            action == RoomAction.END -> session?.finish(false, RoomExit.LEFT)
            updated == null -> Unit
            joined -> session?.room = updated
            else -> preview = updated
        }
    }

    fun handOverAndLeave(next: String) = changes.run("leave") { session?.handOverAndLeave(next) }

    private companion object {
        val HIDDEN = listOf(403, 404, 410)
    }
}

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
        refresh(pulled = false)
    }

    override fun onCleared() = changes.close()

    fun refresh(pulled: Boolean = true) = load.refresh(pulled) { outcome { page = api.invitations(context, id, null) } }

    fun loadOlder() {
        val old = page ?: return
        val cursor = old.next ?: return
        load.older {
            outcome {
                val older = api.invitations(context, id, cursor)
                page = RoomInvitations((old.entries + older.entries).distinctBy { it.account.id }, older.next)
            }
        }
    }

    fun invite(person: Account, speaker: Boolean) = changes.run(person.id) {
        api.act(context, id, if (speaker) RoomAction.INVITE_SPEAKER else RoomAction.INVITE, person.id)
        page = page?.let { old ->
            old.copy(
                entries = old.entries.filterNot { it.account.id == person.id } + RoomInvitation(person, speaker),
            )
        }
    }

    fun revoke(person: String) = changes.run(person) {
        api.act(context, id, RoomAction.UNINVITE, person)
        page = page?.let { old -> old.copy(entries = old.entries.filterNot { it.account.id == person }) }
    }
}

/** The form of a new room, or of the settings of [id]. */
@HiltViewModel(assistedFactory = VoiceEditorViewModel.Factory::class)
internal class VoiceEditorViewModel @AssistedInject constructor(
    @Assisted private val context: ReaderContext,
    @Assisted private val id: String?,
    private val api: VoiceRooms,
    private val active: ActiveVoice,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(context: ReaderContext, id: String?): VoiceEditorViewModel
    }

    /** The settings as the server had them when the form opened: what the changes are told from. */
    var original by mutableStateOf<VoiceSettings?>(null)
        private set
    val load = FeedLoad(viewModelScope)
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
        if (id != null) read()
    }

    fun read() {
        if (id != null) load.refresh(pulled = false) { outcome { original = api.room(context, id).settings } }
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

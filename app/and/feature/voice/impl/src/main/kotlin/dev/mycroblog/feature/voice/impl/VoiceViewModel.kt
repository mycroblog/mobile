package dev.mycroblog.feature.voice.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Account
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.Room
import dev.mycroblog.core.model.RoomAction
import dev.mycroblog.core.model.RoomPage
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.VoiceFailure
import dev.mycroblog.core.model.VoiceRooms
import dev.mycroblog.core.model.VoiceSettings
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@HiltViewModel
class VoiceViewModel @Inject constructor(private val api: VoiceRooms, val active: ActiveVoice) : ViewModel() {
    var page by mutableStateOf(RoomPage(emptyList(), null))
    var summary by mutableStateOf<dev.mycroblog.core.model.RoomEntry?>(null)
    private var preview by mutableStateOf<Room?>(null)
    private var attached by mutableStateOf<VoiceSession?>(null)
    val session get() = attached?.session
    var room: Room?
        get() = attached?.room ?: preview
        set(value) {
            if (attached?.joined == true) attached?.room = value else preview = value
        }
    var invitations by mutableStateOf(RoomPage(emptyList(), null))
    var found by mutableStateOf(emptyList<Account>())
    private var error by mutableStateOf<TimelineFailure?>(null)
    val failure get() = error ?: attached?.failure
    private var loading by mutableStateOf(false)
    val busy get() = loading || attached?.starting == true
    val closed get() = attached?.closed == true
    val joined get() = attached?.joined == true
    val mic get() = attached?.mutingAvailable == true
    val live get() = attached?.live.orEmpty()
    val reactions get() = attached?.reactions.orEmpty()
    val connected get() = attached?.connected == true

    fun attach(context: ReaderContext, id: String?) {
        val session = active.current ?: return
        if (session.context == context && (id == null || id == session.room?.id || id == session.target)) {
            attached = session
            error = null
        } else if (attached === session) {
            attached = null
        }
    }
    fun microphone(enabled: Boolean) {
        attached?.microphone(enabled)
    }

    private fun request(block: suspend () -> Unit) {
        if (busy) return
        loading = true
        error = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? VoiceFailure)?.failure ?: TimelineFailure.Unexpected
            } finally {
                loading = false
            }
        }
    }

    private fun append(old: RoomPage, new: RoomPage, more: Boolean) =
        if (!more) new else RoomPage((old.entries + new.entries).distinctBy { it.id }, new.next)

    fun load(context: ReaderContext, history: Boolean, tag: String, more: Boolean = false) = request {
        attached = null
        page = append(page, api.list(context, history, tag, if (more) page.next else null), more)
    }

    fun show(context: ReaderContext, id: String) = request {
        attached = null
        summary = null
        room = null
        try {
            room = api.room(context, id)
        } catch (error: VoiceFailure) {
            if (error.status !in listOf(403, 404, 410)) throw error
            summary = api.summary(context, id)
        }
    }

    fun search(context: ReaderContext, query: String) = request { found = api.search(context, query) }

    fun invites(context: ReaderContext, more: Boolean = false) = request {
        val id = room?.id ?: return@request
        invitations = append(invitations, api.invitations(context, id, if (more) invitations.next else null), more)
    }

    fun create(context: ReaderContext, settings: VoiceSettings, done: () -> Unit) = request {
        attached = active.start(context, null, settings)
        done()
    }

    fun edit(context: ReaderContext, settings: VoiceSettings, done: () -> Unit) = request {
        val id = checkNotNull(room).id
        val updated = api.edit(context, id, settings)
        if (room?.id != id) return@request
        room = updated
        done()
    }

    fun move(context: ReaderContext, previous: String) {
        val destination = room?.id ?: return
        val call = active.current ?: return
        if (call.context == context && call.move(previous, destination)) attached = call
    }

    fun join(context: ReaderContext) = request {
        attached = active.start(context, checkNotNull(room).id, null)
    }

    fun act(context: ReaderContext, action: RoomAction, value: String = "") = request {
        val id = room?.id ?: return@request
        if (action == RoomAction.LISTEN) attached?.silence()
        val updated = api.act(context, id, action, value)
        if (room?.id != id) return@request
        when (action) {
            RoomAction.END -> attached?.finish(false)

            RoomAction.INVITE, RoomAction.INVITE_SPEAKER, RoomAction.UNINVITE -> {
                found = emptyList()
                invitations = api.invitations(context, id, null)
            }

            else -> if (updated != null) room = updated
        }
    }

    fun leave(nextHost: String? = null) = request { attached?.leave(nextHost) }
}

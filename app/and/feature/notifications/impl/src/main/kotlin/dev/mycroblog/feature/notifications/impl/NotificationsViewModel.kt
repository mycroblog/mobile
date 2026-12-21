package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.TimelineLoad
import javax.inject.Inject
import kotlinx.coroutines.launch

/** The root owns one instance per reader so the badge keeps following events while another destination is open. */
@HiltViewModel
class NotificationsViewModel @Inject constructor(private val source: Notifications) : ViewModel() {
    fun state(context: ReaderContext) = source.state(context)
    internal fun items(context: ReaderContext) = source.items(context)
    internal fun account(context: ReaderContext, id: String) = source.account(context, id)

    internal var busy by mutableStateOf(false)
        private set
    internal var failed by mutableStateOf(false)
        private set
    internal var readFailure by mutableStateOf<String?>(null)
        private set

    suspend fun follow(context: ReaderContext) {
        source.stream(context) { result -> failed = result is TimelineLoad.Failed }
    }

    internal fun load(context: ReaderContext, older: Boolean = false) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val result = if (older) source.loadOlder(context) else source.refresh(context)
                failed = result is TimelineLoad.Failed
            } finally {
                busy = false
            }
        }
    }

    internal fun markThrough(context: ReaderContext, id: String) = mutate { source.markThrough(context, id) }

    internal fun dismiss(context: ReaderContext, id: String) = mutate { source.dismiss(context, id) }

    private fun mutate(action: suspend () -> TimelineLoad) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                failed = action() is TimelineLoad.Failed
                if (!failed) readFailure = null
            } finally {
                busy = false
            }
        }
    }

    internal fun read(context: ReaderContext, id: String) {
        readFailure = null
        viewModelScope.launch {
            if (source.markRead(context, id) is TimelineLoad.Failed) readFailure = id
        }
    }
}

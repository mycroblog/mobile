package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineLoad
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.launch

/** The root owns one instance per reader so the badge keeps following events while another destination is open. */
@HiltViewModel
class NotificationsViewModel @Inject constructor(
    private val source: Notifications,
    private val actions: SocialActions,
    private val social: Socials,
) : ViewModel() {
    fun state(context: ReaderContext) = source.state(context)
    internal fun items(context: ReaderContext) = source.items(context)
    internal fun account(context: ReaderContext, id: String) = source.account(context, id)

    internal var requests by mutableStateOf(NotificationRequests())
        private set
    internal val decisions = mutableStateMapOf<String, Boolean>()
    private val tokens = mutableMapOf<Pair<String, Boolean>, String>()

    internal suspend fun refreshRequests(context: ReaderContext) {
        requests = source.requests(context)
    }

    internal fun followBack(context: ReaderContext, item: NotificationItem) = mutate {
        val id = checkNotNull(item.account).id
        actions.act(context, SocialAction(ActionKind.FOLLOW, id)).also {
            if (it == TimelineLoad.Loaded) decisions[item.id] = true
        }
    }

    internal fun decide(context: ReaderContext, item: NotificationItem, accept: Boolean) = mutate {
        val follow = item.type == "follow_request"
        val id = checkNotNull(if (follow) item.account?.id else item.details.interactionId)
        val feed = SocialFeed(if (follow) SocialKind.FOLLOW_REQUESTS else SocialKind.INTERACTION_REQUESTS)
        val key = tokens.getOrPut(item.id to accept) { UUID.randomUUID().toString() }
        social.manage(context, feed, CommunityAction.Decide(id, accept), key).also {
            if (it == TimelineLoad.Loaded) {
                decisions[item.id] = accept
                tokens.remove(item.id to accept)
                refreshRequests(context)
            }
        }
    }

    internal var busy by mutableStateOf(false)
        private set
    internal var failed by mutableStateOf(false)
        private set
    internal var readFailure by mutableStateOf<String?>(null)
        private set

    suspend fun follow(context: ReaderContext) {
        source.stream(context, onRequests = { held, senders ->
            requests = requests.copy(held = held, senders = senders)
        }) { result -> failed = result is TimelineLoad.Failed }
    }

    internal fun load(context: ReaderContext, older: Boolean = false) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val result = if (older) source.loadOlder(context) else source.refresh(context)
                failed = result is TimelineLoad.Failed
                if (!older) refreshRequests(context)
            } finally {
                busy = false
            }
        }
    }

    internal fun markThrough(context: ReaderContext, id: String) = mutate { source.markThrough(context, id) }

    internal fun dismiss(context: ReaderContext, items: List<NotificationItem>) = mutate {
        for (item in items) {
            val result = source.dismiss(context, item.id)
            if (result is TimelineLoad.Failed) return@mutate result
        }
        TimelineLoad.Loaded
    }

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

    internal fun read(context: ReaderContext, ids: List<String>) {
        readFailure = null
        viewModelScope.launch {
            for (id in ids) {
                if (source.markRead(context, id) is TimelineLoad.Failed) readFailure = id
            }
        }
    }
}

package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.launch

/** A change that the server did not take, for the message that offers to try [again]. */
internal class FailedChange(val failure: TimelineFailure, val again: () -> Unit)

/** The root owns one instance per reader so the badge keeps following events while another destination is open. */
@HiltViewModel
class NotificationsViewModel @Inject constructor(private val source: Notifications, private val social: Socials) :
    ViewModel() {
    fun state(context: ReaderContext) = source.state(context)
    internal fun items(context: ReaderContext) = source.items(context)

    internal var requests by mutableStateOf(NotificationRequests())
        private set
    internal val decisions = mutableStateMapOf<String, Boolean>()
    private val tokens = mutableMapOf<Pair<String, Boolean>, String>()

    internal var loading by mutableStateOf(false)
        private set
    internal var refreshing by mutableStateOf(false)
        private set
    internal var loadingOlder by mutableStateOf(false)
        private set

    /** Why the newest notifications could not be read. */
    internal var failure by mutableStateOf<TimelineFailure?>(null)
        private set
    internal var olderFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** A change of the reader is on its way. */
    internal var changing by mutableStateOf(false)
        private set
    internal var failedChange by mutableStateOf<FailedChange?>(null)
        private set

    /** The group the reader has just dismissed. It can still be taken back, and is not sent before that has passed. */
    internal var dismissing by mutableStateOf<List<String>?>(null)
        private set

    /** The notifications that are out of the list before the server has dismissed them. */
    internal var hidden by mutableStateOf(emptySet<String>())
        private set

    internal suspend fun refreshRequests(context: ReaderContext) {
        requests = source.requests(context, requests)
    }

    internal fun decide(context: ReaderContext, item: NotificationItem, accept: Boolean): Unit =
        change({ decide(context, item, accept) }) {
            val follow = item.type == "follow_request"
            val id = checkNotNull(if (follow) item.account?.id else item.details.interactionId)
            val feed = SocialFeed(if (follow) SocialKind.FOLLOW_REQUESTS else SocialKind.INTERACTION_REQUESTS)
            val key = tokens.getOrPut(item.id to accept) { UUID.randomUUID().toString() }
            val result = social.manage(context, feed, CommunityAction.Decide(id, accept), key)
            if (result == TimelineLoad.Loaded) {
                decisions[item.id] = accept
                tokens.remove(item.id to accept)
                refreshRequests(context)
            }
            (result as? TimelineLoad.Failed)?.failure
        }

    suspend fun follow(context: ReaderContext) {
        source.stream(context, onRequests = { held, senders ->
            requests = requests.copy(held = held, senders = senders)
        }) { result -> failure = (result as? TimelineLoad.Failed)?.failure }
    }

    internal fun load(context: ReaderContext, pulled: Boolean = false) {
        if (loading) return
        loading = true
        refreshing = pulled
        olderFailure = null
        viewModelScope.launch {
            try {
                launch { refreshRequests(context) }
                failure = (source.refresh(context) as? TimelineLoad.Failed)?.failure
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    internal fun loadOlder(context: ReaderContext) {
        if (loading || loadingOlder) return
        loadingOlder = true
        olderFailure = null
        viewModelScope.launch {
            try {
                olderFailure = (source.loadOlder(context) as? TimelineLoad.Failed)?.failure
            } finally {
                loadingOlder = false
            }
        }
    }

    internal fun markThrough(context: ReaderContext, id: String): Unit = change({ markThrough(context, id) }) {
        (source.markThrough(context, id) as? TimelineLoad.Failed)?.failure
    }

    internal fun dismiss(context: ReaderContext, items: List<NotificationItem>) {
        sendDismissal(context)
        dismissing = items.map { it.id }
        hidden = hidden + items.map { it.id }
    }

    internal fun undoDismissal() {
        hidden = hidden - dismissing.orEmpty().toSet()
        dismissing = null
    }

    /** The time to take a dismissal back has passed, or the reader has left the list. */
    internal fun sendDismissal(context: ReaderContext) {
        val ids = dismissing ?: return
        dismissing = null
        viewModelScope.launch {
            val result = source.dismiss(context, ids)
            hidden = hidden - ids.toSet()
            result.failure?.let { failure ->
                failedChange = FailedChange(failure) {
                    dismissing = result.failed.toList()
                    hidden = hidden + result.failed
                    sendDismissal(context)
                }
            }
        }
    }

    internal fun read(context: ReaderContext, ids: List<String>) {
        viewModelScope.launch {
            val result = source.markRead(context, ids)
            result.failure?.let { failure ->
                failedChange = FailedChange(failure) { read(context, result.failed.toList()) }
            }
        }
    }

    internal fun forgetFailure() {
        failedChange = null
    }

    private fun change(again: () -> Unit, action: suspend () -> TimelineFailure?) {
        if (changing) return
        changing = true
        failedChange = null
        viewModelScope.launch {
            try {
                failedChange = action()?.let { FailedChange(it, again) }
            } finally {
                changing = false
            }
        }
    }
}

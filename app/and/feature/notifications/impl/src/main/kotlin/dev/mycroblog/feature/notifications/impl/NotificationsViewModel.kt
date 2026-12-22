package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.NotificationChange
import dev.mycroblog.core.model.NotificationItem
import dev.mycroblog.core.model.NotificationRequests
import dev.mycroblog.core.model.Notifications
import dev.mycroblog.core.model.OpenList
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.StoredNotifications
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.social.Writes
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The notifications with what the store knows of their list, which only tell something together. */
internal data class StoredInbox(
    val items: List<NotificationItem>,
    val page: StoredNotifications,
    val requests: NotificationRequests,
)

/** The root owns one instance per reader so the badge keeps following events while another destination is open. */
@HiltViewModel
class NotificationsViewModel @Inject constructor(
    private val source: Notifications,
    private val social: Socials,
    private val writes: Writes,
    private val lists: OpenLists = OpenLists(),
) : ViewModel() {
    fun state(context: ReaderContext) = source.state(context)
    internal fun items(context: ReaderContext) = source.items(context)

    private val held = mutableMapOf<ReaderContext, OpenList>()
    private val inboxes = mutableMapOf<ReaderContext, StateFlow<StoredInbox?>>()

    /** The stored notifications, or null until they were read. They outlive the list being covered or turned. */
    internal fun inbox(context: ReaderContext): StateFlow<StoredInbox?> = inboxes.getOrPut(context) {
        held[context] = lists.open(context, OpenLists.NOTIFICATIONS).also(::addCloseable)
        combine(source.items(context), source.state(context), source.requests(context), ::StoredInbox)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), null)
    }

    /** The reader sees the notifications [ids]. */
    internal fun reading(context: ReaderContext, ids: List<String>) {
        held[context]?.place = ids
    }

    /** Whose list the reader has come to and not left yet, whether the app is in front or not. */
    private var visiting by mutableStateOf<ReaderContext?>(null)

    /** What was unread since the reader came to the list. It keeps its mark there, although the list has read it. */
    internal var marked by mutableStateOf(emptySet<String>())
        private set

    /** What the server did not take as read. It is not asked again before the list was read or looked at anew. */
    private var refused by mutableStateOf(emptySet<String>())
    private var asking = emptySet<String>()

    /** The notification through which all were read last. */
    private var through: String? = null

    /** The reader has come to the list, or is still there. */
    internal fun arrive(context: ReaderContext) {
        if (visiting == context) return
        marked = emptySet()
        visiting = context
    }

    /** Another screen has taken the place of the list. */
    internal fun leave() {
        visiting = null
        marked = emptySet()
    }

    /** Reads what the list shows, now and as it changes, while the reader is there and looks at it. */
    internal suspend fun look(context: ReaderContext, mentions: Boolean) {
        refused = emptySet()
        through = null
        combine(
            inbox(context).filterNotNull(),
            snapshotFlow { visiting == context },
            snapshotFlow { refused },
        ) { inbox, here, _ -> inbox.takeIf { here } }.filterNotNull().collect { readListed(context, it, mentions) }
    }

    /**
     * Under all, everything up to the newest notification is read, also what is not loaded. Under the mentions, each
     * one listed is.
     */
    private fun readListed(context: ReaderContext, inbox: StoredInbox, mentions: Boolean) {
        val unread = inbox.items.filterNot { it.read }
        marked = marked + unread.map { it.id }
        if (mentions) {
            val ids = unread.filter { it.isMention }.map { it.id } - refused - asking
            if (ids.isEmpty()) return
            asking = asking + ids
            var failed = emptySet<String>()
            writes.send(context, "looking" to ids, ids, {
                val result = source.markRead(context, ids)
                failed = result.failed
                result.failure?.let { TimelineLoad.Failed(it) } ?: TimelineLoad.Loaded
            }) {
                asking = asking - ids.toSet()
                refused = refused + failed
            }
        } else {
            val newest = inbox.items.firstOrNull()?.id ?: return
            if (inbox.page.unreadCount == 0 && unread.isEmpty()) return
            if (newest == through || newest in refused) return
            through = newest
            writes.send(context, ALL, newest, { source.markThrough(context, newest) }) { failure ->
                if (failure != null) {
                    if (through == newest) through = null
                    refused = refused + newest
                }
            }
        }
    }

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

    /** The group the reader has just dismissed. It can still be taken back, and is not sent before that has passed. */
    internal var dismissing by mutableStateOf<List<String>?>(null)
        private set

    /** The notifications that are out of the list before the server has dismissed them. */
    internal var hidden by mutableStateOf(emptySet<String>())
        private set

    internal suspend fun refreshRequests(context: ReaderContext) = source.refreshRequests(context)

    /** Whether the reader follows a new follower, as far as the server told. */
    internal val followed = mutableStateMapOf<String, Boolean>()

    /** Why it is not known of the others. */
    internal var followedFailure by mutableStateOf<TimelineFailure?>(null)
        private set
    private var checks by mutableIntStateOf(0)
    internal val checkingFollowed get() = checks > 0
    private var followers = emptyList<String>()

    /** Asks about the [people] who are not known to be followed, as the reader may have followed them elsewhere. */
    internal suspend fun checkFollowed(context: ReaderContext, people: List<String>) {
        followers = people
        val asked = people.filter { followed[it] != true }
        if (asked.isEmpty()) return
        checks++
        try {
            val answer = social.followed(context, asked)
            followed += answer.known
            followedFailure = answer.failure
        } finally {
            checks--
        }
    }

    internal fun retryFollowed(context: ReaderContext) {
        if (!checkingFollowed) viewModelScope.launch { checkFollowed(context, followers) }
    }

    /** What a request asks to decide on. */
    private fun subject(item: NotificationItem): String? =
        if (item.type == "follow_request") item.account?.id else item.details.interactionId

    internal fun deciding(context: ReaderContext, item: NotificationItem): Boolean =
        subject(item)?.let { writes.sending(context, it) } == true

    internal fun decide(context: ReaderContext, item: NotificationItem, accept: Boolean) {
        val id = subject(item) ?: return
        val feed = SocialFeed(
            if (item.type == "follow_request") SocialKind.FOLLOW_REQUESTS else SocialKind.INTERACTION_REQUESTS,
        )
        change(context, id, accept) {
            val key = tokens.getOrPut(item.id to accept) { UUID.randomUUID().toString() }
            val result = social.manage(context, feed, CommunityAction.Decide(id, accept), key)
            if (result == TimelineLoad.Loaded) {
                decisions[item.id] = accept
                tokens.remove(item.id to accept)
                refreshRequests(context)
            }
            result
        }
    }

    suspend fun follow(context: ReaderContext) {
        source.stream(context) { result -> failure = (result as? TimelineLoad.Failed)?.failure }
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
                if (failure == null) refused = emptySet()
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
        partly(context, "dismissal" to ids, { source.dismiss(context, ids).also { hidden = hidden - ids.toSet() } }) {
            dismissing = it
            hidden = hidden + it
            sendDismissal(context)
        }
    }

    internal fun read(context: ReaderContext, ids: List<String>): Unit =
        partly(context, "reading" to ids, { source.markRead(context, ids) }) { read(context, it) }

    private fun change(context: ReaderContext, target: Any, change: Any, send: suspend () -> TimelineLoad): Unit =
        writes.send(context, target, change, send) { failure ->
            if (failure != null) writes.tell(context, target, failure) { change(context, target, change, send) }
        }

    /** Sends a change of several notifications. What the server did not take can be sent [again]. */
    private fun partly(
        context: ReaderContext,
        target: Any,
        send: suspend () -> NotificationChange,
        again: (List<String>) -> Unit,
    ) {
        var failed = emptyList<String>()
        writes.send(context, target, target, {
            val result = send()
            failed = result.failed.toList()
            result.failure?.let { TimelineLoad.Failed(it) } ?: TimelineLoad.Loaded
        }) { failure -> if (failure != null) writes.tell(context, target, failure) { again(failed) } }
    }

    private companion object {
        const val ALL = "all notifications"
        const val STOP_MILLIS = 5_000L
    }
}

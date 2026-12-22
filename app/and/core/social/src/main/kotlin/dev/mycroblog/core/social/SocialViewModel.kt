package dev.mycroblog.core.social

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.adds
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Scoped to one navigation entry. A changed search or tab cancels only the obsolete page request. */
@HiltViewModel
class SocialViewModel @Inject constructor(private val repository: Socials, private val actions: SocialActions) :
    ViewModel() {
    private val loads = mutableMapOf<Pair<ReaderContext, SocialFeed>, FeedLoad>()
    private val shown = mutableMapOf<String, Pair<ReaderContext, SocialFeed>>()

    var writing by mutableStateOf(false)
        private set
    var writeFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    /** The form that sent the last change; null for a button, whose failure the screen tells. */
    var writingForm by mutableStateOf<String?>(null)
        private set

    /** The form whose change the server has taken, until [closed]. */
    var savedForm by mutableStateOf<String?>(null)
        private set

    /** What the server offers a search, or null when it is not known. */
    var options by mutableStateOf<SearchOptions?>(null)
        private set
    var optionsFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    private var retry: Pair<CommunityAction, String>? = null
    private var lastChange: (() -> Unit)? = null

    fun observe(context: ReaderContext, feed: SocialFeed) = repository.observe(context, feed)

    fun load(context: ReaderContext, feed: SocialFeed): FeedLoad =
        loads.getOrPut(context to feed) { FeedLoad(viewModelScope) }

    /**
     * Shows [feed] in the [place] of a screen, and loads it. A list whose newest page replaces the older ones is
     * loaded once, so that returning to it keeps the pages read.
     */
    fun open(context: ReaderContext, feed: SocialFeed?, place: String = "list") {
        val target = feed?.let { context to it }
        val previous = if (target == null) shown.remove(place) else shown.put(place, target)
        if (previous != null && previous != target) {
            loads[previous]?.cancel()
            // A search leaves a feed for each term.
            if (previous.second.kind != SocialKind.PROFILE) loads.remove(previous)
        }
        if (feed == null) return
        val load = load(context, feed)
        if (load.loading || (load.current && feed.kind in restarting)) return
        refresh(context, feed, pulled = false)
    }

    fun refresh(context: ReaderContext, feed: SocialFeed, pulled: Boolean = true) =
        load(context, feed).refresh(pulled) { repository.load(context, feed) }

    fun loadOlder(context: ReaderContext, feed: SocialFeed) =
        load(context, feed).older { repository.load(context, feed, older = true) }

    fun manage(context: ReaderContext, feed: SocialFeed, action: CommunityAction, form: String? = null) =
        change(form = form) {
            // The same change sent again is the same to the server, whose answer may have been lost.
            val token = retry?.takeIf { it.first == action }?.second ?: UUID.randomUUID().toString()
            retry = action to token
            repository.manage(context, feed, action, token).also {
                if (it == TimelineLoad.Loaded) {
                    retry = null
                    if (action.adds) refresh(context, feed, pulled = false)
                }
            }
        }

    // All rows on a screen share a single observer of pending favourites for this account.
    private val queues = mutableMapOf<ReaderContext, StateFlow<List<PendingAction>>>()
    var lastTarget by mutableStateOf<Pair<ReaderContext, String>?>(null)
        private set

    fun pending(context: ReaderContext) = queues.getOrPut(context) {
        actions.pending(context).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), emptyList())
    }

    suspend fun search(context: ReaderContext, feed: SocialFeed) = repository.load(context, feed)

    fun checkSearch(context: ReaderContext) {
        viewModelScope.launch {
            val result = repository.searchOptions(context)
            options = result.options
            optionsFailure = result.failure
        }
    }

    fun conversation(context: ReaderContext, id: String, hide: Boolean) =
        change { repository.conversation(context, id, hide) }

    /** Opening a conversation reads it, beside whatever else is sent. It stays unread when that fails. */
    fun readConversation(context: ReaderContext, id: String) {
        viewModelScope.launch { repository.conversation(context, id, hide = false) }
    }

    fun update(
        context: ReaderContext,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
        form: String,
    ) = change(form = form) { repository.updateProfile(context, original, changes, avatar, header) }

    fun act(context: ReaderContext, action: SocialAction) = change(context to action.id) {
        actions.act(context, action)
    }

    fun vote(context: ReaderContext, post: PostRecord, choices: List<Int>) {
        val poll = post.poll ?: return
        act(context, SocialAction(ActionKind.VOTE, post.id, pollId = poll.id, choices = choices))
    }

    fun resolve(context: ReaderContext, id: String, retry: Boolean) = change {
        if (retry) actions.retry(context, id) else actions.discard(context, id)
        TimelineLoad.Loaded
    }

    /** Sends the change that failed last once more. */
    fun retryWrite() {
        lastChange?.invoke()
    }

    fun forgetWriteFailure() {
        writeFailure = null
    }

    /** The [form] has closed, or opens without what became of it before. */
    fun closed(form: String) {
        if (savedForm == form) savedForm = null
        if (writingForm == form) writeFailure = null
    }

    private fun change(
        target: Pair<ReaderContext, String>? = null,
        form: String? = null,
        block: suspend () -> TimelineLoad,
    ) {
        if (writing) return
        lastChange = { change(target, form, block) }
        lastTarget = target
        writingForm = form
        writing = true
        writeFailure = null
        savedForm = null
        viewModelScope.launch {
            try {
                writeFailure = (block() as? TimelineLoad.Failed)?.failure
                if (writeFailure == null) savedForm = form
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                writeFailure = TimelineFailure.Unexpected
            } finally {
                writing = false
            }
        }
    }

    suspend fun details(context: ReaderContext, request: PostDetailRequest) = actions.details(context, request)

    private companion object {
        /** The lists whose newest page takes the place of all the pages read. */
        val restarting = setOf(
            SocialKind.ACCOUNT, SocialKind.PROFILE, SocialKind.BLOCKS, SocialKind.MUTES, SocialKind.FOLLOW_REQUESTS,
            SocialKind.INTERACTION_REQUESTS, SocialKind.NOTIFICATION_REQUESTS, SocialKind.REQUEST_ITEMS,
            SocialKind.LIST_ACCOUNTS,
        )
    }
}

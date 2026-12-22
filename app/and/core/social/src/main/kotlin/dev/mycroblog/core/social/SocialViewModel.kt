package dev.mycroblog.core.social

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.OpenList
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.PendingAction
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostRecord
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.core.model.adds
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How the change that a form sent stands. */
sealed interface FormWrite {
    data object Sending : FormWrite
    data object Saved : FormWrite
    data class Failed(val failure: TimelineFailure) : FormWrite
}

/** What an action changes. A queued one changes only what waits on this device, and holds nothing else up. */
val SocialAction.target: Any
    get() = when (kind) {
        ActionKind.FAVOURITE, ActionKind.UNFAVOURITE, ActionKind.FOLLOW, ActionKind.UNFOLLOW -> "queue" to id
        ActionKind.REVOKE_QUOTE -> id to text
        else -> id
    }

/** What a change of an account tool changes. New lists and filters are told apart from those there are. */
val CommunityAction.target: Any
    get() = when (this) {
        is CommunityAction.Note -> id
        is CommunityAction.ShowBoosts -> id
        is CommunityAction.Subscribe -> id
        is CommunityAction.RemoveFollower -> id
        is CommunityAction.NameList -> id ?: "new list"
        is CommunityAction.DeleteList -> id
        is CommunityAction.Membership -> list to account
        is CommunityAction.Hashtag -> "#$name"
        is CommunityAction.SaveFilter -> id ?: "new filter"
        is CommunityAction.DeleteFilter -> id
        is CommunityAction.Read -> id
        is CommunityAction.Decide -> id
        is CommunityAction.Restore -> id
    }

/** Scoped to one navigation entry. A changed search or tab cancels only the obsolete page request. */
@HiltViewModel
class SocialViewModel @Inject constructor(
    private val repository: Socials,
    private val actions: SocialActions,
    private val writes: Writes,
    private val timelines: TimelineStore,
    private val lists: OpenLists = OpenLists(),
) : ViewModel() {
    private val loads = mutableMapOf<Pair<ReaderContext, SocialFeed>, FeedLoad>()
    private val shown = mutableMapOf<String, Pair<ReaderContext, SocialFeed>>()

    /** Why the last change of a target failed, until it is made again. */
    private val refused = mutableStateMapOf<Pair<ReaderContext, Any>, TimelineFailure>()

    /** The forms that sent a change, until [closed]. */
    private val forms = mutableStateMapOf<String, FormWrite>()

    /** The changes whose answer did not come, with the key that lets the server recognize them. */
    private val unanswered = mutableMapOf<Pair<ReaderContext, CommunityAction>, String>()

    /** What the server offers a search, or null when it is not known. */
    var options by mutableStateOf<SearchOptions?>(null)
        private set
    var optionsFailure by mutableStateOf<TimelineFailure?>(null)
        private set

    private val pages = mutableMapOf<Pair<ReaderContext, SocialFeed>, StateFlow<SocialPage?>>()
    private val held = mutableMapOf<Pair<ReaderContext, SocialFeed>, OpenList>()

    /**
     * What the store holds of [feed], or null until it was read. It outlives the screen being covered or turned, so
     * that a list has its entries in the first frame after that, and keeps its place.
     */
    fun observe(context: ReaderContext, feed: SocialFeed): StateFlow<SocialPage?> = pages.getOrPut(context to feed) {
        held[context to feed] = lists.open(context, feed.key)
        repository.observe(context, feed).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), null)
    }

    /** The reader of [feed] sees the entries [ids]. */
    fun reading(context: ReaderContext, feed: SocialFeed, ids: List<String>) {
        held[context to feed]?.place = ids
    }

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
            if (previous.second.kind != SocialKind.PROFILE) {
                loads.remove(previous)
                pages.remove(previous)
                held.remove(previous)?.close()
            }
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
        change(context, action.target, action, form) {
            // The same change sent again is the same to the server, whose answer may have been lost.
            val key = unanswered.getOrPut(context to action) { UUID.randomUUID().toString() }
            repository.manage(context, feed, action, key).also {
                if (it == TimelineLoad.Loaded) {
                    unanswered -= context to action
                    if (action.adds) refresh(context, feed, pulled = false)
                }
            }
        }

    // All rows on a screen share a single observer of pending favourites for this account.
    private val queues = mutableMapOf<ReaderContext, StateFlow<List<PendingAction>>>()

    fun pending(context: ReaderContext) = queues.getOrPut(context) {
        actions.pending(context).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), emptyList())
    }

    private val opened = mutableMapOf<ReaderContext, StateFlow<Map<String, PostState>>>()

    /** What the reader opened of the posts, by their IDs, on whichever screen it was. */
    fun postStates(context: ReaderContext): StateFlow<Map<String, PostState>> = opened.getOrPut(context) {
        timelines.postStates(context)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MILLIS), emptyMap())
    }

    fun setPostState(context: ReaderContext, post: String, state: PostState) {
        viewModelScope.launch { timelines.setPostState(context, post, state) }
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
        change(context, id, hide) { repository.conversation(context, id, hide) }

    /** Opening a conversation reads it up to its newest [message]. It stays unread when that fails. */
    fun readConversation(context: ReaderContext, id: String, message: String) =
        writes.send(context, id, "read $message", { repository.conversation(context, id, hide = false) })

    fun update(
        context: ReaderContext,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
        form: String,
    ) = change(context, form, changes, form) { repository.updateProfile(context, original, changes, avatar, header) }

    fun act(context: ReaderContext, action: SocialAction, form: String? = null) =
        change(context, action.target, action, form) { actions.act(context, action) }

    fun vote(context: ReaderContext, post: PostRecord, choices: List<Int>) {
        val poll = post.poll ?: return
        act(context, SocialAction(ActionKind.VOTE, post.id, pollId = poll.id, choices = choices))
    }

    fun resolve(context: ReaderContext, id: String, retry: Boolean) = change(context, id, retry) {
        if (retry) actions.retry(context, id) else actions.discard(context, id)
        TimelineLoad.Loaded
    }

    /** Whether a change of [target] is on its way, from this screen or another. Only [target] waits for it. */
    fun sending(context: ReaderContext, target: Any): Boolean = writes.sending(context, target)

    /** Why the last change of [target] made here failed. */
    fun failure(context: ReaderContext, target: Any): TimelineFailure? = refused[context to target]

    /** What became of the change that the form [name] sent last. */
    fun form(name: String): FormWrite? = forms[name]

    /** The [form] has closed, or opens without what became of it before. */
    fun closed(form: String) {
        forms -= form
    }

    override fun onCleared() {
        forms.clear()
        held.values.forEach(OpenList::close)
    }

    /** The [form] tells of a failure while it is open. Otherwise the app does, wherever the reader is by then. */
    private fun change(
        context: ReaderContext,
        target: Any,
        change: Any,
        form: String? = null,
        send: suspend () -> TimelineLoad,
    ) {
        refused -= context to target
        if (form != null) forms[form] = FormWrite.Sending
        writes.send(context, target, change, send) { failure ->
            if (failure != null) refused[context to target] = failure
            if (form != null && form in forms) {
                forms[form] = if (failure == null) FormWrite.Saved else FormWrite.Failed(failure)
            } else if (failure != null) {
                writes.tell(context, target, failure) { change(context, target, change, send = send) }
            }
        }
    }

    suspend fun details(context: ReaderContext, request: PostDetailRequest) = actions.details(context, request)

    private companion object {
        const val STOP_MILLIS = 5_000L

        /** The lists whose newest page takes the place of all the pages read. */
        val restarting = setOf(
            SocialKind.ACCOUNT, SocialKind.PROFILE, SocialKind.BLOCKS, SocialKind.MUTES, SocialKind.FOLLOW_REQUESTS,
            SocialKind.INTERACTION_REQUESTS, SocialKind.NOTIFICATION_REQUESTS, SocialKind.REQUEST_ITEMS,
            SocialKind.LIST_ACCOUNTS,
        )
    }
}

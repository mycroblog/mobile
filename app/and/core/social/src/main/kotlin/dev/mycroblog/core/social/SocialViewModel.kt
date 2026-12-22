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
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Scoped to one navigation entry. A changed search or tab cancels only the obsolete page request. */
@HiltViewModel
class SocialViewModel @Inject constructor(private val repository: Socials, private val actions: SocialActions) :
    ViewModel() {
    private var page: Job? = null
    var loading by mutableStateOf(false)
        private set
    var writing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<TimelineFailure?>(null)
        private set
    var writeFailure by mutableStateOf<TimelineFailure?>(null)
        private set
    var options by mutableStateOf(dev.mycroblog.core.model.SearchOptions())
        private set

    private var retry: Pair<CommunityAction, String>? = null

    fun manage(context: ReaderContext, feed: SocialFeed, action: CommunityAction) = change {
        val token = retry?.takeIf { it.first == action }?.second ?: UUID.randomUUID().toString()
        retry = action to token
        repository.manage(context, feed, action, token).also { if (it == TimelineLoad.Loaded) retry = null }
    }

    fun observe(context: ReaderContext, feed: SocialFeed) = repository.observe(context, feed)

    // All rows on a screen share a single observer of pending favourites for this account.
    private val queues = mutableMapOf<ReaderContext, StateFlow<List<PendingAction>>>()
    var lastTarget by mutableStateOf<Pair<ReaderContext, String>?>(null)
        private set

    fun pending(context: ReaderContext) = queues.getOrPut(context) {
        actions.pending(context).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000, 0), emptyList())
    }
    suspend fun search(context: ReaderContext, feed: SocialFeed) = repository.load(context, feed)

    fun checkSearch(context: ReaderContext) {
        viewModelScope.launch { options = repository.searchOptions(context) }
    }

    private var openedProfile: Pair<ReaderContext, SocialFeed>? = null

    fun open(context: ReaderContext, feed: SocialFeed?) {
        val profile = feed?.takeIf { it.kind == dev.mycroblog.core.model.SocialKind.PROFILE }?.let { context to it }
        // Loading a profile replaces its full history with the first page. Keep it when returning from a post.
        if (profile != null && profile == openedProfile) return
        openedProfile = profile
        load(context, feed)
    }

    fun load(context: ReaderContext, feed: SocialFeed?, older: Boolean = false) {
        page?.cancel()
        loading = feed != null
        failure = null
        if (feed == null) return
        page = viewModelScope.launch {
            failure = (repository.load(context, feed, older) as? TimelineLoad.Failed)?.failure
            loading = false
        }
    }

    fun conversation(context: ReaderContext, id: String, hide: Boolean) =
        change { repository.conversation(context, id, hide) }

    fun update(
        context: ReaderContext,
        feed: SocialFeed,
        original: ProfileDraft,
        changes: ProfileDraft,
        avatar: ByteArray?,
        header: ByteArray?,
    ) = change { repository.updateProfile(context, feed, original, changes, avatar, header) }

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

    private fun change(target: Pair<ReaderContext, String>? = null, block: suspend () -> TimelineLoad) {
        if (writing) return
        lastTarget = target
        writing = true
        writeFailure = null
        viewModelScope.launch {
            try {
                writeFailure = (block() as? TimelineLoad.Failed)?.failure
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
}

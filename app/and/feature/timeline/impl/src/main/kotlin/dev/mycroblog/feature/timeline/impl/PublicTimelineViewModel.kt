package dev.mycroblog.feature.timeline.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.Accounts
import dev.mycroblog.core.model.HomeTimeline
import dev.mycroblog.core.model.OpenList
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.PublicTimeline
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerAddress
import dev.mycroblog.core.model.ShownContext
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelineLoader
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelineStore
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The state of a public timeline's screen ([timeline]) in the reader's context: the posts come from the store, and it
 * asks [TimelineLoader] to load the newest posts when it opens and on pull to refresh, and older ones at the end of the
 * list. Choosing another server, or showing another account, switches it to that context's timeline. [now] is the clock, for the rate limit.
 */
abstract class PublicTimelineViewModel(
    private val timeline: Timeline,
    private val accounts: Accounts,
    private val repository: TimelineStore,
    private val sync: TimelineLoader,
    private val lists: OpenLists,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val state = MutableStateFlow(PublicTimelineUiState())
    val uiState: StateFlow<PublicTimelineUiState> = state.asStateFlow()

    private var context: ReaderContext? = null
    private var held: OpenList? = null
    private var blockedUntil = 0L
    private var refreshJob: Job? = null
    private var olderJob: Job? = null

    /** The IDs of the posts that were there when the reader pulled the list, until the refresh ends. */
    private var pulledOver: Set<String>? = null

    /** The route owns the subscription. A retained back stack keeps the state but no open stream. */
    suspend fun observe() {
        accounts.shown.map { shown ->
            when {
                shown is ShownContext.SignedIn && shown.account.needsSignIn -> null
                timeline == HomeTimeline && shown !is ShownContext.SignedIn -> null
                timeline is PublicTimeline && timeline !in shown.timelines -> null
                else -> shown.context
            }
        }.distinctUntilChanged().collectLatest { shown ->
            if (context != shown) {
                blockedUntil = 0L
                state.value = PublicTimelineUiState(server = shown?.origin?.let(ServerAddress::parse), context = shown)
                context = shown
                held?.close()
                held = shown?.let { lists.open(it, timeline.apiName) }
            }
            if (shown != null) {
                try {
                    read(shown)
                } finally {
                    refreshJob?.cancel()
                    olderJob?.cancel()
                    pulledOver = null
                    state.update { it.copy(refreshing = false, loadingOlder = false) }
                }
            }
        }
    }

    /** What is read together is shown together, and only then does the network change it. */
    private suspend fun read(current: ReaderContext) = coroutineScope {
        val position = if (state.value.positionReady) null else repository.position(current, timeline)
        val first = CompletableDeferred<Unit>()
        launch {
            combine(
                repository.posts(current, timeline),
                repository.state(current, timeline),
                repository.postStates(current),
            ) { posts, stored, states ->
                { shown: PublicTimelineUiState ->
                    shown.positionLoaded(position).copy(
                        read = true,
                        posts = posts,
                        loaded = stored.loaded,
                        hasOlder = stored.hasOlder,
                        trimmed = stored.trimmed,
                        openContent = states.filterValues { it.contentOpen }.keys,
                        shownMedia = states.filterValues { it.mediaShown }.keys,
                    )
                }
            }.collect { change ->
                state.update(change)
                first.complete(Unit)
            }
        }
        first.await()
        if (current.accountId == null) {
            refresh()
        } else {
            sync.stream(current, timeline) { load ->
                val failure = load.failure()
                state.update { it.copy(refreshFailure = failure) }
            }
        }
    }

    /** The reader sees the posts [ids]. */
    fun reading(ids: List<String>) {
        held?.place = ids
    }

    override fun onCleared() {
        held?.close()
    }

    /** Loads the newest posts for a reader who pulled the list, which then shows them ([PublicTimelineUiState.pulled]). */
    fun pull() {
        val posts = state.value.posts
        val before = posts.mapTo(mutableSetOf()) { it.id }
        if (isBlocked()) {
            state.update { it.copy(pulled = PulledPosts(posts, before)) }
            return
        }
        pulledOver = before
        refresh()
    }

    /** The list showed what the pull read. */
    fun onPulled() {
        state.update { it.copy(pulled = null) }
    }

    /** Loads the newest posts, as on open and on pull to refresh. */
    fun refresh() {
        val readerContext = context ?: return
        if (refreshJob?.isActive == true || isBlocked()) return
        state.update { it.copy(refreshing = true, refreshFailure = null) }
        refreshJob = viewModelScope.launch {
            val load = sync.refresh(readerContext, timeline)
            val pulled = pulledOver?.let { PulledPosts(repository.posts(readerContext, timeline).first(), it) }
            pulledOver = null
            val failure = load.failure()
            state.update { it.copy(refreshing = false, refreshFailure = failure, pulled = pulled ?: it.pulled) }
        }
    }

    /** Starts again from the newest page, when this device no longer has the place where the older ones continue. */
    fun reload() {
        val readerContext = context ?: return
        if (refreshJob?.isActive == true || isBlocked()) return
        state.update { it.copy(refreshing = true, refreshFailure = null) }
        refreshJob = viewModelScope.launch {
            val load = sync.reload(readerContext, timeline)
            state.update { it.copy(refreshing = false, refreshFailure = load.failure()) }
        }
    }

    /** Loads the next older page, when the reader reaches the end of the list. */
    fun loadOlder() {
        val readerContext = context ?: return
        val current = state.value
        if (!current.hasOlder || current.olderFailure != null || olderJob?.isActive == true || isBlocked()) return
        state.update { it.copy(loadingOlder = true) }
        olderJob = viewModelScope.launch {
            val load = sync.loadOlder(readerContext, timeline)
            state.update { it.copy(loadingOlder = false, olderFailure = load.failure()) }
        }
    }

    /** Tries the older page that failed again. */
    fun retryOlder() {
        if (isBlocked()) return
        state.update { it.copy(olderFailure = null) }
        loadOlder()
    }

    /** The screen restored the saved position (or found its anchor gone); from now on the position is saved. */
    fun onPositionRestored() {
        state.update { it.positionResolved() }
    }

    /** The reader scrolled: the post at the top is [anchorId], [offset] pixels past its top. */
    fun savePosition(anchorId: String, offset: Int) {
        val readerContext = context ?: return
        if (!state.value.positionReady) return
        viewModelScope.launch { repository.savePosition(readerContext, timeline, TimelinePosition(anchorId, offset)) }
    }

    /** Opens or closes the content warning of [postId]; the store keeps it across the end of the process. */
    fun toggleContent(postId: String) {
        val current = state.value
        save(postId, PostState(postId !in current.openContent, postId in current.shownMedia))
    }

    /** Shows or hides the sensitive media of [postId]; the store keeps it across the end of the process. */
    fun toggleMedia(postId: String) {
        val current = state.value
        save(postId, PostState(postId in current.openContent, postId !in current.shownMedia))
    }

    private fun save(postId: String, postState: PostState) {
        val readerContext = context ?: return
        // Shown at once; the store's answer confirms it.
        state.update {
            it.copy(
                openContent = it.openContent.with(postId, postState.contentOpen),
                shownMedia = it.shownMedia.with(postId, postState.mediaShown),
            )
        }
        viewModelScope.launch { repository.setPostState(readerContext, postId, postState) }
    }

    private fun isBlocked(): Boolean = now() < blockedUntil

    private fun TimelineLoad.failure(): TimelineFailure? {
        val failure = (this as? TimelineLoad.Failed)?.failure ?: return null
        if (failure is TimelineFailure.RateLimited) failure.retryAtMillis?.let(::blockUntil)
        return failure
    }

    /** Refuses requests until [retryAt], as the server's `Retry-After` asks. */
    private fun blockUntil(retryAt: Long) {
        blockedUntil = retryAt
        state.update { it.copy(rateLimited = true) }
        viewModelScope.launch {
            delay((retryAt - now()).coerceAtLeast(0))
            state.update { it.copy(rateLimited = false) }
        }
    }
}

private fun Set<String>.with(id: String, present: Boolean): Set<String> = if (present) this + id else this - id

/** The home timeline of the signed-in account. */
@HiltViewModel
class HomeTimelineViewModel @Inject constructor(
    accounts: Accounts,
    repository: TimelineStore,
    sync: TimelineLoader,
    lists: OpenLists = OpenLists(),
) : PublicTimelineViewModel(HomeTimeline, accounts, repository, sync, lists)

/** The local timeline's screen state. */
@HiltViewModel
class LocalTimelineViewModel @Inject constructor(
    accounts: Accounts,
    repository: TimelineStore,
    sync: TimelineLoader,
    lists: OpenLists = OpenLists(),
) : PublicTimelineViewModel(PublicTimeline.LOCAL, accounts, repository, sync, lists)

/** The federated timeline's screen state. */
@HiltViewModel
class FederatedTimelineViewModel @Inject constructor(
    accounts: Accounts,
    repository: TimelineStore,
    sync: TimelineLoader,
    lists: OpenLists = OpenLists(),
) : PublicTimelineViewModel(PublicTimeline.FEDERATED, accounts, repository, sync, lists)

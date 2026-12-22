package dev.mycroblog.feature.timeline.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.OpenLists
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ThreadFailure
import dev.mycroblog.core.model.ThreadLoad
import dev.mycroblog.core.model.ThreadLoader
import dev.mycroblog.core.model.ThreadPost
import dev.mycroblog.core.model.ThreadStore
import dev.mycroblog.core.model.TimelineStore
import dev.mycroblog.feature.timeline.api.ThreadKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the thread of a post shows, all of it read from the store and the state of its load. */
data class ThreadUiState(
    /** The post opened. */
    val postId: String,
    /** The posts of the thread in order, or the post alone before the thread was read. */
    val posts: List<ThreadPost> = emptyList(),
    /** Whether the store holds the thread read from the server, not only the post. */
    val loaded: Boolean = false,
    /** Whether the thread is being read, on open or by pull to refresh. */
    val refreshing: Boolean = false,
    /** Why the last read failed, until the next one starts. */
    val failure: ThreadFailure? = null,
    /** Whether a 429 still forbids another request. */
    val rateLimited: Boolean = false,
    /** The posts whose content warning the reader opened. */
    val openContent: Set<String> = emptySet(),
    /** The posts whose sensitive media the reader showed. */
    val shownMedia: Set<String> = emptySet(),
) {
    /** The post is gone or not visible to the reader (404). */
    val gone: Boolean get() = failure == ThreadFailure.Gone

    /** The index of the post opened in [posts], or -1. */
    val focusIndex: Int get() = posts.indexOfFirst { it.id == postId }
}

/**
 * The state of the thread of the post of [key], in the reader's context of the key: the posts come from the store,
 * and it asks [ThreadLoader] to read the thread when it opens and on pull to refresh.
 */
@HiltViewModel(assistedFactory = ThreadViewModel.Factory::class)
class ThreadViewModel @AssistedInject constructor(
    @Assisted key: ThreadKey,
    repository: ThreadStore,
    private val timelines: TimelineStore,
    private val sync: ThreadLoader,
    lists: OpenLists = OpenLists(),
) : ViewModel() {
    private val now: () -> Long = System::currentTimeMillis

    @AssistedFactory
    interface Factory {
        fun create(key: ThreadKey): ThreadViewModel
    }

    private val context = key.context
    private val postId = key.postId
    private val state = MutableStateFlow(ThreadUiState(postId))
    val uiState: StateFlow<ThreadUiState> = state.asStateFlow()

    private var blockedUntil = 0L
    private var refreshJob: Job? = null

    init {
        addCloseable(lists.open(context, OpenLists.thread(postId)))
        viewModelScope.launch {
            repository.thread(context, postId).collect { stored ->
                state.update {
                    // A visible timeline can receive a deletion while this detail pane is open.
                    val removed = it.posts.isNotEmpty() && stored.posts.isEmpty()
                    it.copy(
                        posts = stored.posts,
                        loaded = stored.loaded,
                        failure = if (removed) ThreadFailure.Gone else it.failure,
                    )
                }
            }
        }
        viewModelScope.launch {
            timelines.postStates(context).collect { states ->
                state.update {
                    it.copy(
                        openContent = states.filterValues { s -> s.contentOpen }.keys,
                        shownMedia = states.filterValues { s -> s.mediaShown }.keys,
                    )
                }
            }
        }
        refresh()
    }

    /** Reads the post and its thread again, as on open and on pull to refresh. */
    fun refresh() {
        if (refreshJob?.isActive == true || now() < blockedUntil) return
        state.update { it.copy(refreshing = true, failure = null) }
        refreshJob = viewModelScope.launch {
            val failure = (sync.refresh(context, postId) as? ThreadLoad.Failed)?.failure
            if (failure is ThreadFailure.RateLimited) failure.retryAtMillis?.let(::blockUntil)
            state.update { it.copy(refreshing = false, failure = failure) }
        }
    }

    /** Opens or closes the content warning of [id]; the store keeps it, as in the timelines. */
    fun toggleContent(id: String) {
        val current = state.value
        save(id, PostState(id !in current.openContent, id in current.shownMedia))
    }

    /** Shows or hides the sensitive media of [id]; the store keeps it, as in the timelines. */
    fun toggleMedia(id: String) {
        val current = state.value
        save(id, PostState(id in current.openContent, id !in current.shownMedia))
    }

    private fun save(id: String, postState: PostState) {
        state.update {
            it.copy(
                openContent = if (postState.contentOpen) it.openContent + id else it.openContent - id,
                shownMedia = if (postState.mediaShown) it.shownMedia + id else it.shownMedia - id,
            )
        }
        viewModelScope.launch { timelines.setPostState(context, id, postState) }
    }

    private fun blockUntil(retryAt: Long) {
        blockedUntil = retryAt
        state.update { it.copy(rateLimited = true) }
        viewModelScope.launch {
            delay((retryAt - now()).coerceAtLeast(0))
            state.update { it.copy(rateLimited = false) }
        }
    }
}

package dev.mycroblog.core.social

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
    var searchable by mutableStateOf(false)
        private set

    fun observe(context: ReaderContext, feed: SocialFeed) = repository.observe(context, feed)
    fun pending(context: ReaderContext) = actions.pending(context)
    fun checkSearch(context: ReaderContext) {
        viewModelScope.launch { searchable = repository.searchable(context) }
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

    fun update(context: ReaderContext, name: String, bio: String) =
        change { repository.updateProfile(context, name, bio) }

    fun act(context: ReaderContext, action: SocialAction) = change { actions.act(context, action) }

    fun resolve(context: ReaderContext, id: String, retry: Boolean) = change {
        if (retry) actions.retry(context, id) else actions.discard(context, id)
        TimelineLoad.Loaded
    }

    private fun change(block: suspend () -> TimelineLoad) {
        if (writing) return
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

    suspend fun source(context: ReaderContext, id: String) = actions.source(context, id)
}
